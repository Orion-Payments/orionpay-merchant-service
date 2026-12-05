-- V7 (DB-04, ADR 0003): partidas dobradas daqui para frente.
-- Todo journal novo precisa ter pelo menos 2 lançamentos e soma dos débitos = soma dos créditos. O lado do lojista
-- continua como era; a contrapartida vai para uma conta da casa (OrionPay). O histórico anterior (um lado só) fica
-- marcado como legado e fora da regra: nenhum valor é alterado.

-- 1. Contas da casa: ledger_account deixa de ser só do lojista.
ALTER TABLE accounting.ledger_account
    ADD COLUMN IF NOT EXISTS kind VARCHAR(20) NOT NULL DEFAULT 'MERCHANT';
ALTER TABLE accounting.ledger_account
    ADD CONSTRAINT ck_ledger_account_kind CHECK (kind IN ('MERCHANT', 'HOUSE'));
ALTER TABLE accounting.ledger_account
    ALTER COLUMN merchant_id DROP NOT NULL;
ALTER TABLE accounting.ledger_account
    ADD CONSTRAINT ck_ledger_account_owner CHECK (kind = 'HOUSE' OR merchant_id IS NOT NULL);

INSERT INTO accounting.ledger_account (id, account_code, active, balance, account_id, merchant_id, version, created_at, kind)
SELECT gen_random_uuid(), code, true, 0, gen_random_uuid(), NULL, 0, now(), 'HOUSE'
FROM (VALUES
    ('HOUSE_SETTLEMENT'),   -- liquidação a pagar ao lojista (contrapartida do crédito de parcela)
    ('HOUSE_ANTICIPATION'), -- antecipação concedida (contrapartida do crédito antecipado + taxa)
    ('HOUSE_FEE_REVENUE'),  -- receita de taxas (taxa de antecipação)
    ('HOUSE_PAYOUT'),       -- saques a pagar / banco (contrapartida do saque e do estorno de saque)
    ('HOUSE_REFUND')        -- estornos de venda (contrapartida da reserva, baixa e reversão de estorno)
) AS house(code)
WHERE NOT EXISTS (SELECT 1 FROM accounting.ledger_account a WHERE a.account_code = house.code);

-- 2. Lado do lançamento (D = débito, C = crédito). Legado fica nulo.
ALTER TABLE accounting.ledger_entry
    ADD COLUMN IF NOT EXISTS side VARCHAR(1);
ALTER TABLE accounting.ledger_entry
    ADD CONSTRAINT ck_ledger_entry_side CHECK (side IS NULL OR side IN ('D', 'C'));
ALTER TABLE accounting.ledger_entry
    ADD CONSTRAINT ck_ledger_entry_amount CHECK (amount IS NULL OR amount > 0);

-- 3. Journals anteriores: marcados como legado (só a marca; nenhum valor muda).
ALTER TABLE accounting.journal
    ADD COLUMN IF NOT EXISTS legacy BOOLEAN NOT NULL DEFAULT false;
UPDATE accounting.journal SET legacy = true;

-- 4. Regra: journal novo balanceado. Constraint trigger ADIADA: confere no COMMIT, depois de todos os lançamentos
--    da transação (o lado do lojista e a contrapartida entram em INSERTs separados). Vale para qualquer serviço
--    que grave no razão (merchant-service, settlement, payout).
CREATE OR REPLACE FUNCTION accounting.check_journal_balanced() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    j_legacy  BOOLEAN;
    n_entries INTEGER;
    n_no_side INTEGER;
    total_d   NUMERIC;
    total_c   NUMERIC;
BEGIN
    SELECT legacy INTO j_legacy FROM accounting.journal WHERE id = NEW.journal_id;
    IF j_legacy IS DISTINCT FROM false THEN
        RETURN NULL; -- legado (ou journal inexistente, que a FK já barra)
    END IF;

    SELECT count(*),
           count(*) FILTER (WHERE side IS NULL),
           COALESCE(sum(amount) FILTER (WHERE side = 'D'), 0),
           COALESCE(sum(amount) FILTER (WHERE side = 'C'), 0)
      INTO n_entries, n_no_side, total_d, total_c
      FROM accounting.ledger_entry
     WHERE journal_id = NEW.journal_id;

    IF n_entries < 2 OR n_no_side > 0 OR total_d <> total_c THEN
        RAISE EXCEPTION 'DB-04: journal % desbalanceado (lançamentos=%, sem lado=%, débitos=%, créditos=%)',
            NEW.journal_id, n_entries, n_no_side, total_d, total_c
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER trg_journal_balanced
    AFTER INSERT OR UPDATE ON accounting.ledger_entry
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION accounting.check_journal_balanced();
