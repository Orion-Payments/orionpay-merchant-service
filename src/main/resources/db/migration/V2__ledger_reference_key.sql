-- DB-01: impede crédito/débito repetido do mesmo fato no razão.
-- reference_key = '<TIPO>:<correlation_id>', preenchida por quem grava o lançamento:
--   merchant-service (LedgerRepositoryAdapter.saveEntry) e settlement-service (crédito por parcela).
-- Lançamentos antigos ficam com NULL e não participam da unicidade.
-- Idempotente: pode rodar mais de uma vez. Aplicar ANTES do deploy (ddl-auto: validate).

ALTER TABLE accounting.ledger_entry
    ADD COLUMN IF NOT EXISTS reference_key VARCHAR(150);

CREATE UNIQUE INDEX IF NOT EXISTS ux_ledger_entry_reference_key
    ON accounting.ledger_entry (reference_key)
    WHERE reference_key IS NOT NULL;
