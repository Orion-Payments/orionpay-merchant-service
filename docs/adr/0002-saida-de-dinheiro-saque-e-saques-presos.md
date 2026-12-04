# ADR 0002: dinheiro só sai pelo saque; saques presos são do payout

- **Status:** aceito (2026-12-04)
- **Itens:** FIN-05, FIN-09
- **Depende de:** [ADR 0001](0001-saldo-do-lojista-e-dinheiro-liberado.md)

## Contexto

No teste ponta a ponta de 04/12/2026 apareceram três donos para dinheiro saindo do saldo do lojista:

1. **merchant-service** (`WithdrawMoneyUseCase`): o saque completo. Reserva o valor (`DEBIT:<id do saque>` e saldo − valor), chama o PIX na hora e confirma ou estorna (`CREDIT:<id do saque>`). No timeout do banco, deixa `accounting.payout` em `WAITING_BANK_CONFIRMATION` e não volta mais nele.
2. **orionpay-merchant-payout** (`payoutOrchestratorJob`): pagava direto das parcelas `SCHEDULED` vencidas (`ops.payout_instruction`) e baixava o saldo com `UPDATE`. Era um segundo caminho de saída, que disputava a parcela com o settlement e não seguia a ADR 0001.
3. **orionpay-merchant-reconciliation** (`payoutReconcilerJob`, o "Zelador"): resolvia os saques presos, mas lançava `WITHDRAWAL_COMPLETED` ao confirmar (débito de novo na soma do razão) e marcava `FAILED` sem devolver o dinheiro. Filtrava por `updated_at`, que o merchant-service não preenche, então não encontrava nada.

## Decisão

| Fato | Quem faz | Lançamento |
|---|---|---|
| Saque (reserva, PIX, confirmação ou estorno imediato) | merchant-service (`WithdrawMoneyUseCase`) | `DEBIT:<id>` na reserva; `CREDIT:<id>` se o banco recusar |
| Saque preso por timeout (`WAITING_BANK_CONFIRMATION` há mais de 5 min) | **orionpay-merchant-payout** (`stuckWithdrawalJob`), dono único | banco pagou: `COMPLETED`, **sem lançamento**; banco não pagou: `FAILED` + `CREDIT:<id>`; banco não sabe: continua esperando |

Regras:

- **Dinheiro só sai do saldo pelo saque.** Nenhum serviço paga a partir da agenda (`ops.settlement_entry`).
- **O estorno de saque usa sempre `CREDIT:<id do saque>`**, no merchant-service e no payout. O índice único de `reference_key` impede devolver duas vezes, mesmo que os dois serviços tentem.
- **Concluir um saque preso não lança nada:** o `DEBIT` da reserva já baixou o saldo.
- A busca de saques presos usa `COALESCE(updated_at, created_at)`.

## Consequências

- O payout deixou de pagar parcelas (`payoutOrchestratorJob` e `payoutReprocessingJob` removidos). `ops.payout_instruction` ficou sem uso.
- A reconciliation deixou de mexer em saques (Zelador removido). Deploy: reconciliation junto ou depois do payout.
- A consulta ao banco no payout ainda é **simulada**. Para a consulta real, o merchant-service precisa gravar o id do PIX (end-to-end id) em `accounting.payout.external_reference` (FIN-09).
- O FIN-05 fica parcialmente resolvido: o job que finaliza o saque preso existe; falta o retry do cliente receber o mesmo 202.
