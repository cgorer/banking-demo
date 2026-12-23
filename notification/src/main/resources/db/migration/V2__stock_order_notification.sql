-- Bir hisse emrinin tek sonucu, dolayısıyla tek bildirimi vardır. Bir kez yazılır, değişmez.
CREATE TABLE stock_order_notification (
    order_id     UUID PRIMARY KEY,
    sender_iban  VARCHAR(26)    NOT NULL,
    symbol       VARCHAR(6)     NOT NULL,
    quantity     BIGINT         NOT NULL CHECK (quantity > 0),
    price        NUMERIC(19, 2) NOT NULL CHECK (price > 0),
    amount       NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    outcome      VARCHAR(20)    NOT NULL,
    failure_code VARCHAR(40),
    message      TEXT           NOT NULL,
    created_at   TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CHECK ((outcome = 'COMPLETED') = (failure_code IS NULL))
);
