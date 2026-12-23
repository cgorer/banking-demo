package com.bank.transfer.client;

import com.google.protobuf.Any;
import com.google.rpc.ErrorInfo;
import io.grpc.BindableService;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.StatusProto;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Gerçek ağ üzerinden konuşan sahte katılımcı. İstemci araya giren bir proxy'ye bağlanır; proxy
 * kopunca istemci, karşı tarafın bağlantısı koptuğunda gördüğünü görür.
 */
public final class FakeGrpcServer implements AutoCloseable {

  private final BindableService service;
  private final int port;
  private final List<Socket> connections = new CopyOnWriteArrayList<>();
  private Server server;
  private ServerSocket proxy;

  public FakeGrpcServer(BindableService service) {
    this.service = service;
    this.port = freePort();
    start();
  }

  public String target() {
    return "dns:///127.0.0.1:" + port;
  }

  void start() {
    try {
      server =
          NettyServerBuilder.forAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
              .addService(service)
              .build()
              .start();
      proxy = new ServerSocket();
      proxy.setReuseAddress(true);
      proxy.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    var listener = proxy;
    var serverPort = server.getPort();
    Thread.ofPlatform().daemon().start(() -> accept(listener, serverPort));
  }

  /** Sunucuyu kapatır; port artık dinlenmez. */
  void stop() {
    close(proxy);
    breakConnections(false);
    server.shutdownNow();
  }

  /** Süren çağrıları keserek kapanır; bağlantı kopmaz. */
  void shutdownDuringCall() {
    server.shutdownNow();
  }

  /**
   * @param reset {@code true} ise bağlantı RST ile, değilse FIN ile kopar
   */
  public void breakConnections(boolean reset) {
    for (var socket : connections) {
      try {
        if (reset) {
          socket.setSoLinger(true, 0);
        }
      } catch (IOException e) {
        // Zaten kapanmış.
      }
      close(socket);
    }
    connections.clear();
  }

  @Override
  public void close() {
    stop();
  }

  /** Sözleşmedeki hata: durum kodu ve {@code ErrorInfo} ayrıntısı. */
  public static StatusRuntimeException error(Status.Code code, String domain, String reason) {
    return StatusProto.toStatusRuntimeException(
        com.google.rpc.Status.newBuilder()
            .setCode(code.value())
            .addDetails(
                Any.pack(ErrorInfo.newBuilder().setDomain(domain).setReason(reason).build()))
            .build());
  }

  static int freePort() {
    try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void accept(ServerSocket listener, int serverPort) {
    try {
      while (true) {
        var client = listener.accept();
        var upstream = new Socket(InetAddress.getLoopbackAddress(), serverPort);
        connections.add(client);
        connections.add(upstream);
        Thread.ofPlatform().daemon().start(() -> copy(client, upstream));
        Thread.ofPlatform().daemon().start(() -> copy(upstream, client));
      }
    } catch (IOException e) {
      // Proxy kapandı.
    }
  }

  private static void copy(Socket from, Socket to) {
    try {
      from.getInputStream().transferTo(to.getOutputStream());
    } catch (IOException e) {
      // Bağlantı koptu.
    }
    close(to);
  }

  private static void close(AutoCloseable closeable) {
    try {
      closeable.close();
    } catch (Exception e) {
      // Kapanırken oluşan hata sonucu değiştirmez.
    }
  }
}
