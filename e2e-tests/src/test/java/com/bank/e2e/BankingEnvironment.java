package com.bank.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.ExposedPort;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * Beş gerçek servis, beş veritabanı ve Temporal; hepsi ayrı konteynerde ve rastgele portlarda.
 * Testler tek ortamı paylaşır, her test kendi hesabını açar.
 */
final class BankingEnvironment {

  private static final BankingEnvironment SHARED = new BankingEnvironment();
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final AtomicInteger ACCOUNT_NUMBERS = new AtomicInteger(5000);

  private final Network network = Network.newNetwork();
  private final GenericContainer<?> temporal =
      new GenericContainer<>("temporalio/temporal:1.11.0")
          .withNetwork(network)
          .withNetworkAliases("temporal")
          // Veri dosyada: durdurulup başlatılınca süren havaleler kaybolmaz.
          .withCommand(
              "server",
              "start-dev",
              "--ip",
              "0.0.0.0",
              "--headless",
              "--db-filename",
              "/home/temporal/temporal.db")
          .waitingFor(Wait.forSuccessfulCommand("temporal operator cluster health"));

  final Service account = new Service("account", 8182);
  final Service fraud = new Service("fraud", 8282);
  final Service fastGateway = new Service("fast-gateway", 8382);
  final Service notification = new Service("notification", 8482);
  final Service transfer = new Service("transfer", 8082);

  private BankingEnvironment() {
    transfer
        .application
        .dependsOn(temporal)
        .withEnv("SPRING_TEMPORAL_CONNECTION_TARGET", "temporal:7233")
        .withEnv("PARTICIPANTS_ACCOUNT_BASEURL", "http://account:8182")
        .withEnv("PARTICIPANTS_FRAUD_BASEURL", "http://fraud:8282")
        .withEnv("PARTICIPANTS_FASTGATEWAY_BASEURL", "http://fast-gateway:8382")
        .withEnv("PARTICIPANTS_NOTIFICATION_BASEURL", "http://notification:8482");
    Startables.deepStart(
            List.of(
                account.application,
                fraud.application,
                fastGateway.application,
                notification.application,
                transfer.application))
        .join();
  }

  static BankingEnvironment shared() {
    return SHARED;
  }

  /**
   * @return verilen bakiyeyle açılmış yeni hesabın IBAN'ı
   */
  String openAccount(String balance) {
    var iban = iban("0006200000%012d".formatted(ACCOUNT_NUMBERS.getAndIncrement()));
    account.execute(
        "INSERT INTO account (iban, balance) VALUES ('%s', %s)".formatted(iban, balance));
    return iban;
  }

  /**
   * @return karşı bankada, simülatörün verilen modla davranacağı yeni bir IBAN
   */
  String receiver(String behavior) {
    var iban = iban("0006400000%012d".formatted(ACCOUNT_NUMBERS.getAndIncrement()));
    setBehavior(iban, behavior);
    return iban;
  }

  /**
   * @param behavior {@code {"mode":"DROP_NO_RESPONSE","times":1}} gibi
   */
  void setBehavior(String receiver, String behavior) {
    var response =
        exchange(
            HttpRequest.newBuilder(fastGateway.uri("/simulator/behaviors/" + receiver))
                .header("Content-Type", "application/json")
                .PUT(BodyPublishers.ofString(behavior))
                .build());
    if (response.status() != 204) {
      throw new AssertionError(response);
    }
  }

  void stopTemporal() {
    docker().stopContainerCmd(temporal.getContainerId()).exec();
  }

  /** Testin durdurduğu ya da öldürdüğü ne varsa açar ve hazır olmasını bekler. */
  void startStopped() {
    startIfStopped(temporal);
    for (var service : List.of(account, fraud, fastGateway, notification, transfer)) {
      if (startIfStopped(service.application)) {
        await()
            .atMost(Duration.ofSeconds(90))
            .untilAsserted(
                () -> assertThat(service.get("/actuator/health").status()).isEqualTo(200));
      }
    }
  }

  private static boolean startIfStopped(GenericContainer<?> container) {
    if (container.getCurrentContainerInfo().getState().getRunning()) {
      return false;
    }
    docker().startContainerCmd(container.getContainerId()).exec();
    return true;
  }

  private static DockerClient docker() {
    return DockerClientFactory.instance().client();
  }

  /** Türkiye IBAN'ının kontrol basamakları: "TR00" sona, harfler sayıya (T=29, R=27) çevrilir. */
  private static String iban(String accountPart) {
    var remainder = new BigInteger(accountPart + "292700").mod(BigInteger.valueOf(97)).intValue();
    return "TR%02d%s".formatted(98 - remainder, accountPart);
  }

  /** Bir servis ve yalnızca onun kullandığı veritabanı. */
  final class Service {

    private final int port;
    private final PostgreSQLContainer database;
    private final GenericContainer<?> application;

    private Service(String name, int port) {
      this.port = port;
      this.database =
          new PostgreSQLContainer("postgres:18-alpine")
              .withNetwork(network)
              .withNetworkAliases(name + "-db")
              .withDatabaseName(name)
              .withUsername(name)
              .withPassword(name);
      this.application =
          new GenericContainer<>("eclipse-temurin:25-jre-alpine")
              .withNetwork(network)
              .withNetworkAliases(name)
              .withCopyFileToContainer(MountableFile.forHostPath(jarOf(name)), "/app.jar")
              .withCommand("java", "-jar", "/app.jar")
              .withEnv("SPRING_DATASOURCE_URL", "jdbc:postgresql://" + name + "-db:5432/" + name)
              .withEnv("SPRING_DATASOURCE_USERNAME", name)
              .withEnv("SPRING_DATASOURCE_PASSWORD", name)
              .withExposedPorts(port)
              .dependsOn(database)
              .waitingFor(
                  Wait.forHttp("/actuator/health").withStartupTimeout(Duration.ofSeconds(90)));
    }

    Response get(String path) {
      return exchange(HttpRequest.newBuilder(uri(path)).build());
    }

    Response createTransfer(String key, String sender, String receiver, String amount) {
      return exchange(
          HttpRequest.newBuilder(uri("/transfers"))
              .header("Content-Type", "application/json")
              .header("Idempotency-Key", key)
              .POST(
                  BodyPublishers.ofString(
                      "{\"senderIban\":\"%s\",\"receiverIban\":\"%s\",\"amount\":\"%s\"}"
                          .formatted(sender, receiver, amount)))
              .build());
    }

    /** {@code SIGTERM}: servis elindeki işi bitirip kapanır. */
    void stop() {
      docker().stopContainerCmd(application.getContainerId()).exec();
    }

    /** {@code SIGKILL}: servis o anda ölür. */
    void kill() {
      docker().killContainerCmd(application.getContainerId()).exec();
    }

    long countInLog(String text) {
      return application.getLogs().lines().filter(line -> line.contains(text)).count();
    }

    /** Sorgunun ilk sütunu. */
    List<String> query(String sql) {
      try (var connection = database.createConnection("?loginTimeout=10");
          var rows = connection.createStatement().executeQuery(sql)) {
        var values = new ArrayList<String>();
        while (rows.next()) {
          values.add(rows.getString(1));
        }
        return values;
      } catch (SQLException e) {
        throw new AssertionError(e);
      }
    }

    private void execute(String sql) {
      try (var connection = database.createConnection("?loginTimeout=10");
          var statement = connection.createStatement()) {
        statement.executeUpdate(sql);
      } catch (SQLException e) {
        throw new AssertionError(e);
      }
    }

    /** Yeniden başlayan konteynerin dış portu değişir; bu yüzden her seferinde sorulur. */
    private URI uri(String path) {
      var bindings =
          application
              .getCurrentContainerInfo()
              .getNetworkSettings()
              .getPorts()
              .getBindings()
              .get(ExposedPort.tcp(port));
      if (bindings == null) {
        throw new AssertionError("Konteyner çalışmıyor, port " + port);
      }
      return URI.create(
          "http://%s:%s%s".formatted(application.getHost(), bindings[0].getHostPortSpec(), path));
    }
  }

  private static Path jarOf(String service) {
    var target = Path.of("..", service, "target");
    try (var jars = Files.newDirectoryStream(target, service + "-*.jar")) {
      return jars.iterator().next();
    } catch (IOException | RuntimeException e) {
      throw new IllegalStateException(
          service + " jar'ı yok; ./mvnw -pl e2e-tests -am verify ile çalıştırın", e);
    }
  }

  private static Response exchange(HttpRequest request) {
    try {
      var response = HTTP.send(request, BodyHandlers.ofString());
      return new Response(response.statusCode(), response.body());
    } catch (IOException e) {
      throw new AssertionError(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  record Response(int status, String body) {
    String json(String pointer) {
      return JsonMapper.shared().readTree(body).at(pointer).asString();
    }
  }
}
