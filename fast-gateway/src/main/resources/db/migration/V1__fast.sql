-- Karşı bankanın bir ödeme için verdiği karar. Bir kez yazılır, değişmez.
CREATE TABLE payment (
    transfer_id   UUID PRIMARY KEY,
    sender_iban   VARCHAR(26)    NOT NULL,
    receiver_iban VARCHAR(26)    NOT NULL,
    amount        NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    decision      VARCHAR(30)    NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- Simülatör ayarı. Kaydı olmayan alıcı için davranış ACCEPT'tir.
CREATE TABLE behavior (
    receiver_iban VARCHAR(26) PRIMARY KEY,
    mode          VARCHAR(30) NOT NULL
);
