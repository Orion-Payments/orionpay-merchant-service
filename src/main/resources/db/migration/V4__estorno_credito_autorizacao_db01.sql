-- V4 (antes database/fix_db01_estorno_credito_autorizacao.sql). Sem BEGIN/COMMIT: o Flyway já roda a migration numa transação.
-- Idempotente: só estorna créditos que ainda não têm o DB01_REVERSAL correspondente.
-- DB-01: estorna os créditos feitos na AUTORIZAÇÃO pelo fluxo antigo do merchant-service.
-- Pelo modelo novo, o saldo só recebe dinheiro liberado (liquidação por parcela e antecipação);
-- esses créditos antecipavam recebíveis e, quando a parcela era paga, o settlement-service creditava de novo.
--
-- Identifica os créditos antigos pela descrição gravada pelo código removido:
--   'Liquidação Parcela <n> - Transação: <id>'
-- Para cada um: novo journal + lançamento DEBIT de estorno + baixa no saldo, tudo numa transação.
-- Idempotente: reference_key 'DB01_REVERSAL:<id do crédito original>' impede estornar duas vezes.
-- Pré-requisito: V2__ledger_reference_key.sql aplicada.


CREATE TEMP TABLE db01_creditos ON COMMIT DROP AS
SELECT le.id AS credito_id, le.account_id, le.amount, le.correlation_id, gen_random_uuid() AS journal_id
FROM accounting.ledger_entry le
WHERE le.type = 'CREDIT'
  AND le.description LIKE 'Liquidação Parcela % - Transação: %'
  AND NOT EXISTS (SELECT 1 FROM accounting.ledger_entry r WHERE r.reference_key = 'DB01_REVERSAL:' || le.id);

INSERT INTO accounting.journal (id, created_at, description, reference_id, reference_type)
SELECT journal_id, now(), 'DB-01: estorno de crédito duplicado na autorização', correlation_id, 'DB01_REVERSAL'
FROM db01_creditos;

INSERT INTO accounting.ledger_entry (id, amount, correlation_id, created_at, description, type, version, journal_id, account_id, available_at, reference_key)
SELECT gen_random_uuid(), amount, correlation_id, now(),
       'Estorno DB-01: crédito na autorização duplicava a liquidação - Transação: ' || correlation_id,
       'DEBIT', 0, journal_id, account_id, now(), 'DB01_REVERSAL:' || credito_id
FROM db01_creditos;

UPDATE accounting.ledger_account la
SET balance = la.balance - t.total, last_update = now(), version = la.version + 1
FROM (SELECT account_id, SUM(amount) AS total FROM db01_creditos GROUP BY account_id) t
WHERE la.id = t.account_id;

SELECT count(*) AS creditos_estornados, COALESCE(SUM(amount), 0) AS valor_estornado FROM db01_creditos;

