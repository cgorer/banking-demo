package com.bank.transfer.persistence;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SagaRepository {

  private final JdbcClient jdbc;

  SagaRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Saga'yı ilk adımda ve hemen işlenmeye hazır olarak yazar. */
  public void start(UUID transferId) {
    jdbc.sql("INSERT INTO saga (transfer_id, step) VALUES (:transferId, 'FRAUD_CHECK')")
        .param("transferId", transferId)
        .update();
  }
}
