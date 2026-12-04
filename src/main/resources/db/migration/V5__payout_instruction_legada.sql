-- V5 (antes database/migration_adr0002_payout_instruction_legada.sql). ADR 0002: ops.payout_instruction deixou de ser
-- escrita. A tabela NÃO é apagada (histórico financeiro do modelo antigo), só marcada como legada. Não altera dados.
-- Condicional: em banco novo a tabela não existe (ela era criada pelo schema.sql do payout, fora deste baseline).
DO $$
BEGIN
    IF to_regclass('ops.payout_instruction') IS NOT NULL THEN
        COMMENT ON TABLE ops.payout_instruction IS
            'LEGADO (ADR 0002, 2026-12-04): somente leitura. Histórico do antigo payoutOrchestratorJob, que pagava pela agenda. '
            'Dinheiro só sai pelo saque do merchant-service; saques presos são resolvidos pelo stuckWithdrawalJob do payout.';
    END IF;
END $$;
