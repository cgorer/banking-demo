-- Her uzak çağrı, yapılmadan önce STARTED olarak yazılır. Sonucu yazılmamış satır, çağrının
-- yarım kaldığını ve sonucunun bilinmediğini gösterir.
CREATE TABLE saga_attempt (
    transfer_id UUID        NOT NULL REFERENCES saga (transfer_id),
    step        VARCHAR(20) NOT NULL,
    attempt_no  INTEGER     NOT NULL CHECK (attempt_no > 0),
    outcome     VARCHAR(20) NOT NULL DEFAULT 'STARTED',
    started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    PRIMARY KEY (transfer_id, step, attempt_no),
    CHECK ((outcome = 'STARTED') = (finished_at IS NULL))
);

-- İşçiler sürekli zamanı gelen saga'yı arar; bitenler aramaya girmez.
CREATE INDEX saga_due ON saga (next_attempt_at) WHERE step NOT IN ('DONE', 'MANUAL_REVIEW');
