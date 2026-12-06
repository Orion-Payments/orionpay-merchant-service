# ADR 0004: a parcela só é liberada depois que a bandeira liquida a venda

- **Status:** aceito (2026-12-05)
- **Itens:** FIN-12, FIN-13, FIN-14, FIN-15, FIN-16
- **Depende de:** [ADR 0001](0001-saldo-do-lojista-e-dinheiro-liberado.md), [ADR 0003](0003-partidas-dobradas-no-razao.md)

## Contexto

O settlement-service credita a parcela no saldo do lojista quando `expected_settlement_date` chega, sem saber se a Visa pagou a venda. O ciclo com a bandeira não fechava:

- a venda não guardava o RRN (DE 37), a chave que a Visa devolve na liquidação;
- havia dois geradores do arquivo de compensação no `orionpay-interchange-visa`, e um deles mudava o status da venda do merchant-service para `SETTLEMENT_SENT`;
- ninguém fazia o papel da Visa: o arquivo de compensação ficava na pasta `outbox` e nenhum arquivo de liquidação (TC50) voltava;
- a conciliação comparava com uma transação inventada (`InternalTransactionAdapter` era um stub).

Resultado: uma venda que a Visa não liquidasse seria paga ao lojista do mesmo jeito, com dinheiro da casa.

## Decisão

**Uma parcela só é paga quando a data prevista chegou e a venda foi liquidada pela bandeira e conciliada.**

| Etapa | Onde fica | Quem grava |
|---|---|---|
| RRN e código de autorização da venda | `core.transaction.rrn`, `core.transaction.authorization_code` | merchant-service, na autorização |
| Venda apresentada à bandeira (compensação) | `visa_interchange.visa_clearing_presentation` | interchange, ao gerar o arquivo |
| Liquidação recebida e conciliada | `visa_interchange.visa_settlement_master` (`reconciliation_status`, `transaction_id_orionpay`) | interchange, ao ler o TC50 |
| Parcela paga | `ledger_entry` CREDIT + contrapartida; parcela `PAID` | settlement-service |

Regras:

- **A conciliação casa pelo RRN + código de autorização** com `core.transaction`. Valor igual: `MATCHED`. Valor diferente: `DISPUTED`. Sem venda correspondente: `UNMATCHED_VISA`.
- **O settlement-service só paga parcela de venda `MATCHED`.** Ele lê `visa_settlement_master` (só leitura); a tabela continua sendo do interchange.
- **`DISPUTED` e `UNMATCHED_VISA` não liberam dinheiro.** A parcela fica `SCHEDULED` até alguém resolver a divergência.
- **Nenhum serviço altera a venda de outro.** O interchange não muda mais `core.transaction.status`; o envio para a bandeira fica na tabela dele.
- **A antecipação não muda:** é a casa adiantando o próprio dinheiro, com o risco que já tinha.
- **Interruptor:** `app.settlement.require-brand-settlement` (padrão `true`). Com `false`, o settlement volta a pagar só pela data. Serve para reverter o deploy sem mexer em código.

## Consequências

- **No deploy, nenhuma parcela é paga até o interchange processar a liquidação.** Interchange, settlement-service e merchant-service (V9, coluna `rrn`) sobem juntos.
- **Vendas anteriores à V9 não têm RRN** e não casam na conciliação. Em produção não há venda (ambiente só de desenvolvimento); se houvesse, precisariam de uma carga do RRN a partir de `switch.transactions` ou do interruptor desligado durante a transição.
- **Simplificação:** a Visa liquida a venda inteira de uma vez. No parcelado lojista real, a bandeira repassa cada parcela no seu vencimento; quando isso for modelado, o portão passa a ser por parcela.
- **Fica para depois:** o lançamento contábil do valor recebido da bandeira (conta "a receber da bandeira" e custo de intercâmbio no razão), o estorno na rede (FIN-17) e o chargeback (FIN-18). O intercâmbio já fica registrado em `visa_settlement_master.amount_interchange`.
- O lado Visa da compensação é simulado pelo `gateway-visa` (`tools/base2`), que lê o arquivo de compensação e devolve o TC50. O layout dos dois arquivos é um contrato entre os dois repositórios.
