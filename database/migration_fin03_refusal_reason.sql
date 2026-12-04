-- FIN-03: grava o motivo da recusa da venda. Idempotente. Aplicar ANTES do deploy (ddl-auto: validate).
ALTER TABLE core.transaction
    ADD COLUMN IF NOT EXISTS refusal_reason VARCHAR(255);
