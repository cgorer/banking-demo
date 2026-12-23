package com.bank.transfer.persistence;

import com.bank.transfer.domain.FailureCode;
import com.bank.transfer.domain.Transfer;
import com.bank.transfer.domain.TransferStatus;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Kafka'ya gidecek olaylar. Kafka'ya buradan yazılmaz; satırları Debezium taşır. */
@Repository
class OutboxRepository {

  private final JdbcClient jdbc;
  private final JsonMapper json;

  OutboxRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * Çağıranın transaction'ında yazar. Olayı zaten varsa bir şey yapmaz: sonucu yazan activity
   * yeniden çalışabilir.
   */
  void addFinished(Transfer transfer) {
    var order = transfer.order();
    var event =
        new TransferFinished(
            transfer.id(),
            order.senderIban().value(),
            order.receiverIban().value(),
            order.amount().toString(),
            transfer.status(),
            transfer.failureCode(),
            Instant.now());
    jdbc.sql(
            """
            INSERT INTO outbox (id, aggregatetype, aggregateid, type, payload)
            VALUES (:id, 'transfer', :transferId, 'TransferFinished', :payload::jsonb)
            ON CONFLICT (aggregateid) DO NOTHING
            """)
        .param("id", UUID.randomUUID())
        .param("transferId", transfer.id().toString())
        .param("payload", json.writeValueAsString(event))
        .update();
  }

  /** {@code contracts/transfer-events.schema.json} */
  private record TransferFinished(
      UUID transferId,
      String senderIban,
      String receiverIban,
      String amount,
      TransferStatus outcome,
      FailureCode failureCode,
      Instant occurredAt) {}
}
