package com.bank.transfer.workflow;

import io.grpc.StatusRuntimeException;
import io.temporal.worker.WorkerFactory;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Workflow ve activity'leri çalıştıran worker'ı açar. Temporal starter'ının kendi açılışı tek kez
 * dener ve Temporal kapalıysa uygulamayı kapatır; burada Temporal gelene kadar denenir.
 *
 * <p>Starter kapanırken de worker'ın işini bitirmesini beklemez. Beklenmezse katılımcı kanalları ve
 * Temporal bağlantısı, eldeki çağrının sonucu yazılamadan kapanır; ödemenin sonucu belirsiz kalır.
 */
@Component
@ConditionalOnProperty(name = "transfer.worker-enabled", matchIfMissing = true)
class WorkerStarter implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(WorkerStarter.class);

  /** Hiçbir katılımcı çağrısı bu kadar sürmez (SPEC 4.4). */
  private static final Duration LONGEST_WAIT = Duration.ofSeconds(30);

  private final WorkerFactory workers;

  WorkerStarter(WorkerFactory workers) {
    this.workers = workers;
  }

  @Scheduled(fixedDelay = 2, timeUnit = TimeUnit.SECONDS)
  void startWhenTemporalIsReachable() {
    if (workers.isStarted()) {
      return;
    }
    try {
      workers.start();
      log.info("Temporal worker'ı başladı");
    } catch (StatusRuntimeException e) {
      log.warn("Temporal'a ulaşılamıyor, worker yeniden denenecek: {}", e.getStatus());
    }
  }

  /** Açılışı {@link #startWhenTemporalIsReachable()} yapar. */
  @Override
  public void start() {}

  @Override
  public void stop() {
    workers.shutdown();
    workers.awaitTermination(LONGEST_WAIT.toSeconds(), TimeUnit.SECONDS);
    if (!workers.isTerminated()) {
      log.warn("Worker {} içinde kapanmadı, eldeki işler yarım kalabilir", LONGEST_WAIT);
    }
  }

  @Override
  public boolean isRunning() {
    return workers.isStarted() && !workers.isShutdown();
  }

  /** Web sunucusu daha büyük bir aşamadadır; önce o yeni istek almayı bırakır. */
  @Override
  public int getPhase() {
    return 0;
  }
}
