CREATE TABLE transfer (
    id                  UUID PRIMARY KEY,
    idempotency_key     VARCHAR(100)   NOT NULL UNIQUE,
    sender_iban         VARCHAR(26)    NOT NULL,
    receiver_iban       VARCHAR(26)    NOT NULL,
    amount              NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    status              VARCHAR(20)    NOT NULL,
    failure_code        VARCHAR(40),
    notification_status VARCHAR(20)    NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CHECK (sender_iban <> receiver_iban)
);

-- Havalenin hangi adımda olduğu. Havaleyle aynı transaction'da yazılır.
CREATE TABLE saga (
    transfer_id        UUID PRIMARY KEY REFERENCES transfer (id),
    step               VARCHAR(20) NOT NULL,
    attempt_count      INTEGER     NOT NULL DEFAULT 0,
    next_attempt_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    locked_until       TIMESTAMPTZ,
    version            BIGINT      NOT NULL DEFAULT 0,
    attention_required BOOLEAN     NOT NULL DEFAULT false
);
