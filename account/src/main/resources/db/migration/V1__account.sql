CREATE TABLE account (
    iban    VARCHAR(26) PRIMARY KEY,
    balance NUMERIC(19, 2) NOT NULL,
    held    NUMERIC(19, 2) NOT NULL DEFAULT 0,
    CHECK (held >= 0 AND balance >= held)
);

-- iban'da FK yok: olmayan hesap için verilen ret kararı da saklanır (SPEC 5.2).
-- iban ve amount yalnızca bloke gelmeden release edilen kayıtta boştur (SPEC 5.3).
CREATE TABLE hold (
    transfer_id    UUID PRIMARY KEY,
    iban           VARCHAR(26),
    amount         NUMERIC(19, 2) CHECK (amount > 0),
    state          VARCHAR(10) NOT NULL CHECK (state IN ('HELD', 'CAPTURED', 'RELEASED', 'REJECTED')),
    rejection_code VARCHAR(30),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (state = 'RELEASED' OR (iban IS NOT NULL AND amount IS NOT NULL)),
    CHECK ((state = 'REJECTED') = (rejection_code IS NOT NULL))
);
