-- ADR 0002 (04/12/2026): o orionpay-merchant-payout não paga mais pela agenda; ops.payout_instruction deixou de
-- ser escrita. A tabela NÃO é apagada: guarda o histórico dos pagamentos feitos pelo modelo antigo (registros
-- financeiros). Só fica marcada como legada. Não altera dados.
COMMENT ON TABLE ops.payout_instruction IS
    'LEGADO (ADR 0002, 2026-12-04): somente leitura. Histórico do antigo payoutOrchestratorJob, que pagava pela agenda. '
    'Dinheiro só sai pelo saque do merchant-service; saques presos são resolvidos pelo stuckWithdrawalJob do payout.';
