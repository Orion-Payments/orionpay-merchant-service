# ADR 0003: partidas dobradas no razão, daqui para frente

- **Status:** aceito (2026-12-04)
- **Itens:** DB-04, FIN-07
- **Depende de:** [ADR 0001](0001-saldo-do-lojista-e-dinheiro-liberado.md), [ADR 0002](0002-saida-de-dinheiro-saque-e-saques-presos.md)

## Contexto

Todo journal do razão (`accounting.journal`) tinha um lado só: o lançamento na conta do lojista, sem contrapartida. Nada garantia que débitos e créditos fechassem, e não havia como saber de onde vinha ou para onde ia o dinheiro do lojista. No banco local havia 21 journals, todos de um lado só.

## Decisão

**Partidas dobradas a partir da migration V7**, sem reescrever o histórico.

- **Contas da casa** (`ledger_account.kind = 'HOUSE'`, sem lojista) recebem a contrapartida:

| Fato | Lojista | Contrapartida (casa) | Quem grava |
|---|---|---|---|
| Parcela paga | CREDIT `C` | `HOUSE_SETTLEMENT` `D` | settlement-service |
| Antecipação | PREPAYMENT_CREDIT `C` (líquido) | `HOUSE_FEE_REVENUE` `C` (taxa) + `HOUSE_ANTICIPATION` `D` (bruto) | merchant-service |
| Saque (reserva) | DEBIT `D` | `HOUSE_PAYOUT` `C` | merchant-service |
| Estorno de saque | CREDIT `C` | `HOUSE_PAYOUT` `D` | merchant-service ou payout (ADR 0002) |
| Estorno de venda (reserva, baixa, reversão) | REFUND_* `D`/`D`/`C` | `HOUSE_REFUND` `C`/`C`/`D` | merchant-service |

- **`ledger_entry.side`** = `D` ou `C`. Contrapartida no **mesmo journal**, com chave `<TIPO>:<correlation_id>:<conta da casa>`.
- **O banco garante:** a constraint trigger `trg_journal_balanced`, adiada para o `COMMIT`, rejeita journal novo com menos de 2 lançamentos, lançamento sem lado, ou soma dos débitos ≠ soma dos créditos. Vale para qualquer serviço que grave no razão.
- **Histórico:** os journals anteriores à V7 ficam marcados `legacy = true` (só a marca; nenhum valor muda) e fora da regra.
- **Alerta:** `JournalBalanceAuditJob` (merchant-service, a cada 10 min) procura journal não legado desbalanceado, o que só aparece se a trigger for contornada.

## Consequências

- **O saldo do lojista não muda.** As somas do razão filtram a conta do lojista, e a contrapartida fica nas contas da casa. A taxa de antecipação sai da conta do lojista (onde era só registro, FIN-08) e vai para a receita de taxas.
- **settlement-service e payout precisam subir junto com a V7:** a partir dela, lançamento de um lado só falha no `COMMIT`.
- O `balance` das contas da casa não é mantido (fica 0); o saldo delas é a soma dos lançamentos.
- Corrigir o histórico (contrapartida dos journals legados) fica para uma decisão futura, com script auditado, nunca com `UPDATE` de valores.
