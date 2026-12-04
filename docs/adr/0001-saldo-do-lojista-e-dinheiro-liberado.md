# ADR 0001: o saldo do lojista é só dinheiro liberado

- **Status:** aceito (2026-12-02)
- **Itens:** DB-01, DB-02, FIN-07

## Contexto

O mesmo valor entrava duas vezes no saldo (`accounting.ledger_account.balance`):

1. o merchant-service creditava cada parcela **na autorização**, com `available_at` = data prevista de liquidação;
2. o `orionpay.merchant.settlement` creditava de novo **no pagamento**.

A antecipação também credita, então uma parcela antecipada entrava duas vezes. O saque debita do saldo sem olhar `available_at`, o que permitia sacar recebíveis futuros e o valor duplicado.

## Decisão

O saldo (`ledger_account.balance` e os `ledger_entry`) representa **só dinheiro liberado** para o lojista.

| Fato | Onde fica | Quem grava |
|---|---|---|
| Venda autorizada (recebível futuro) | `ops.settlement_entry`, status `SCHEDULED` | merchant-service (`SettlementService`) |
| Parcela paga na data | `ledger_entry` CREDIT + saldo; parcela `PAID` | settlement-service, **uma vez por parcela** |
| Parcela antecipada | `ledger_entry` PREPAYMENT_CREDIT/FEE por parcela + saldo; parcela `ANTICIPATED` | merchant-service (`PrepaymentUseCase`, único fluxo) |
| Saque | `ledger_entry` DEBIT + saldo | merchant-service (`WithdrawMoneyUseCase`) |

Regras:

- Cada lançamento tem `reference_key = '<TIPO>:<correlation_id>'`, com índice único parcial. O mesmo fato não entra duas vezes, mesmo com reprocessamento ou dois serviços.
- No crédito de liquidação, `correlation_id` = id da parcela (`ops.settlement_entry.id`), não da venda.
- O saque só debita `balance`, que por definição já é o disponível.

## Consequências

- O saldo deixa de mostrar valores a receber; "a receber" vem da agenda (`settlement_entry`).
- Créditos antigos feitos na autorização foram estornados por `db/migration/V4__estorno_credito_autorizacao_db01.sql` (antes `database/fix_db01_estorno_credito_autorizacao.sql`).
- O settlement-service precisa liquidar por parcela (antes liquidava por venda e marcava todas as parcelas como pagas).
- A antecipação tem um único fluxo (`PrepaymentUseCase`): trava a parcela, aceita só `SCHEDULED` e lança com `correlation_id` = id da parcela (`PREPAYMENT_CREDIT:<id>`, `PREPAYMENT_FEE:<id>`). A simulação (`AnticipationService`) usa o mesmo cálculo (`PrepaymentSimulation`).
