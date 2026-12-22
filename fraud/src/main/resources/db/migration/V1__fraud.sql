CREATE TABLE blacklist (
    iban VARCHAR(26) PRIMARY KEY
);

-- Bir havale için verilen karar. Bir kez yazılır, değişmez.
CREATE TABLE fraud_check (
    transfer_id   UUID PRIMARY KEY,
    receiver_iban VARCHAR(26)    NOT NULL,
    amount        NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    decision      VARCHAR(30)    NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now()
);
