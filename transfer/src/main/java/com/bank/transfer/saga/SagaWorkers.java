package com.bank.transfer.saga;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** İşçileri uygulamayla birlikte başlatır; kapanırken yürüyen saga'ların bitmesini bekler. */
@Component
@EnableConfigurationProperties(SagaProperties.class)
class SagaWorkers implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(SagaWorkers.class);

  /** Yetişmeyen saga'yı kilidi dolunca başka bir işçi devralır. */
  private static final long SHUTDOWN_SECONDS = 20;

  private final SagaWorker worker;
  private final SagaProperties properties;
  private volatile ScheduledExecutorService executor;

  SagaWorkers(SagaWorker worker, SagaProperties properties) {
    this.worker = worker;
    this.properties = properties;
  }

  @Override
  public void start() {
    if (properties.workers() == 0) {
      return;
    }
    var pool = Executors.newScheduledThreadPool(properties.workers());
    executor = pool;
    for (int i = 0; i < properties.workers(); i++) {
      pool.scheduleWithFixedDelay(
          () -> drain(pool), 0, properties.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
    }
  }

  @Override
  public void stop() {
    var pool = executor;
    executor = null;
    if (pool == null) {
      return;
    }
    pool.shutdown();
    try {
      if (!pool.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS)) {
        pool.shutdownNow();
      }
    } catch (InterruptedException e) {
      pool.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public boolean isRunning() {
    return executor != null;
  }

  /** Hata dışarı çıkmamalı; çıkarsa bu işçi bir daha çalışmaz. */
  private void drain(ScheduledExecutorService pool) {
    try {
      while (!pool.isShutdown() && worker.runNext()) {}
    } catch (RuntimeException e) {
      log.error("Saga işçisi hata aldı, yeniden deneyecek", e);
    }
  }
}
