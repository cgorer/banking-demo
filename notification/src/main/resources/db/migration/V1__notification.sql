-- Bir havalenin tek sonucu, dolayısıyla tek bildirimi vardır. Bir kez yazılır, değişmez.
CREATE TABLE notification (
    transfer_id   UUID PRIMARY KEY,
    sender_iban   VARCHAR(26)    NOT NULL,
    receiver_iban VARCHAR(26)    NOT NULL,
    amount        NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    outcome       VARCHAR(20)    NOT NULL,
    failure_code  VARCHAR(40),
    message       TEXT           NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CHECK ((outcome = 'COMPLETED') = (failure_code IS NULL))
);
