-- Saga'yı Temporal yürütür (SPEC-temporal.md). Burada yalnızca müşterinin gördüğü durum kalır.
ALTER TABLE transfer
    ADD COLUMN attention_required BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN workflow_started   BOOLEAN NOT NULL DEFAULT false;

DROP TABLE saga;
