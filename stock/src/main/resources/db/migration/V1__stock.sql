-- Bir emir için verilen karar. Bir kez yazılır, değişmez.
CREATE TABLE stock_order (
    order_id    UUID PRIMARY KEY,
    sender_iban VARCHAR(26)    NOT NULL,
    symbol      VARCHAR(6)     NOT NULL,
    quantity    BIGINT         NOT NULL CHECK (quantity > 0),
    price       NUMERIC(19, 2) NOT NULL CHECK (price > 0),
    decision    VARCHAR(30)    NOT NULL,
    created_at  TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Simülatör ayarı. Kaydı olmayan hisse için davranış ACCEPT'tir.
CREATE TABLE behavior (
    symbol    VARCHAR(6) PRIMARY KEY,
    mode      VARCHAR(30) NOT NULL,
    -- Davranışın kaç yeni emre daha uygulanacağı; NULL ise süresizdir.
    remaining INTEGER CHECK (remaining >= 0)
);
