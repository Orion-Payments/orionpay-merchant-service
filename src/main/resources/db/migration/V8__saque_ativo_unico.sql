-- V8 (FIN-04): no máximo um saque em andamento por lojista.
-- A checagem do caso de uso roda antes da reserva e fora de transação: duas requisições simultâneas, com chaves de
-- idempotência diferentes, passavam as duas. O índice único parcial faz o banco barrar o segundo saque; o
-- WithdrawalLedgerService traduz a violação para ACTIVE_WITHDRAWAL e a reserva inteira (débito incluído) é desfeita.
-- Conferido antes no banco local: nenhum lojista com mais de um saque PENDING/WAITING_BANK_CONFIRMATION.
CREATE UNIQUE INDEX ux_payout_active_per_merchant
    ON accounting.payout (merchant_id)
    WHERE status IN ('PENDING', 'WAITING_BANK_CONFIRMATION');
