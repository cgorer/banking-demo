package com.bank.transfer.workflow;

import io.grpc.StatusRuntimeException;
import io.temporal.worker.WorkerFactory;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Workflow ve activity'leri çalıştıran worker'ı açar. Temporal starter'ının kendi açılışı tek kez
 * dener ve Temporal kapalıysa uygulamayı kapatır; burada Temporal gelene kadar denenir.
 */
@Component
@ConditionalOnProperty(name = "transfer.worker-enabled", matchIfMissing = true)
class WorkerStarter {

  private static final Logger log = LoggerFactory.getLogger(WorkerStarter.class);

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
}
