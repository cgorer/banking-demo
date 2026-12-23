-- Hisse alım emri ve müşterinin gördüğü durumu. Alanlar transfer tablosundakilerle aynı anlamdadır.
CREATE TABLE stock_order (
    id                 UUID PRIMARY KEY,
    idempotency_key    VARCHAR(100)   NOT NULL UNIQUE,
    sender_iban        VARCHAR(26)    NOT NULL,
    symbol             VARCHAR(6)     NOT NULL,
    quantity           BIGINT         NOT NULL CHECK (quantity > 0),
    price              NUMERIC(19, 2) NOT NULL CHECK (price > 0),
    amount             NUMERIC(19, 2) NOT NULL CHECK (amount = quantity * price),
    status             VARCHAR(20)    NOT NULL,
    failure_code       VARCHAR(40),
    attention_required BOOLEAN        NOT NULL DEFAULT false,
    workflow_started   BOOLEAN        NOT NULL DEFAULT false,
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE INDEX stock_order_unstarted ON stock_order (created_at) WHERE NOT workflow_started;
