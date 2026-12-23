-- Debezium'un okuyup Kafka'ya taşıyacağı olaylar (SPEC 18.3.1). Kolon adları Debezium'un
-- varsayılanlarıdır. Satırlar değişmez ve silinmez: okuma konumu kaybolursa olaylar buradan
-- yeniden üretilir.
CREATE TABLE outbox (
    id            UUID PRIMARY KEY,
    aggregatetype VARCHAR(255) NOT NULL,
    aggregateid   VARCHAR(255) NOT NULL UNIQUE, -- bir işlemin tek sonucu, tek olayı vardır
    type          VARCHAR(255) NOT NULL,
    payload       JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Yalnızca yeni olaylar yayınlanır; müşteri tablosu Debezium'a kapalıdır.
CREATE PUBLICATION transfer_outbox FOR TABLE outbox WITH (publish = 'insert');
