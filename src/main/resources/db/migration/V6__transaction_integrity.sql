-- V6 (DB-05): integridade de core.transaction.
-- Conferido antes no banco local: nenhuma linha viola estas regras (sem nulos nas colunas, sem valor <= 0,
-- sem líquido > bruto, e o único NSU repetido é o legado '00' de 30/09/2026, fora da regra de unicidade).

-- Colunas obrigatórias (as entidades já exigem; o banco passava nulo).
ALTER TABLE core.transaction
    ALTER COLUMN merchant_id SET NOT NULL,
    ALTER COLUMN amount SET NOT NULL,
    ALTER COLUMN product_type SET NOT NULL,
    ALTER COLUMN status SET NOT NULL,
    ALTER COLUMN created_at SET NOT NULL;

-- Valor positivo; líquido (quando houver) nunca maior que o bruto.
ALTER TABLE core.transaction
    ADD CONSTRAINT ck_transaction_amounts CHECK (amount > 0 AND (net_amount IS NULL OR net_amount <= amount));

-- NSU da adquirente (STAN, campo 11 do ISO 8583) único por terminal e dia. O STAN tem 6 dígitos e reinicia,
-- por isso o escopo é terminal + dia. Só vale para NSU real (6 dígitos): vendas antigas gravavam o código de
-- resposta no lugar do NSU (bug corrigido no DB-05) e ficam fora da regra, intactas.
CREATE UNIQUE INDEX ux_transaction_nsu_terminal_day
    ON core.transaction (COALESCE(terminal_id::text, source_terminal_sn, terminal_serial_number), nsu, (created_at::date))
    WHERE nsu ~ '^[0-9]{6}$';
