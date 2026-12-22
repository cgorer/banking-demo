package com.bank.transfer.saga;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param workers aynı anda yürütülen havale sayısı; 0 ise bu örnek saga çalıştırmaz
 * @param pollInterval iş yokken veritabanına bakma aralığı
 * @param lease bir işçinin saga'yı tuttuğu süre; en uzun denemeden uzun olmalıdır
 */
@ConfigurationProperties("saga")
record SagaProperties(int workers, Duration pollInterval, Duration lease) {}
