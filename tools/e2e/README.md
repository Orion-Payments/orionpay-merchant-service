# Teste ponta a ponta do ciclo com a bandeira (FIN-19)

**Só ambiente local de desenvolvimento.** O roteiro cria usuários, terminais e cartões de teste e mexe na data das parcelas.

`ciclo_bandeira.py` exercita o ciclo inteiro da ADR 0004, de várias maquininhas até o saque:

1. **Preparação:** N lojistas (o de teste, `contato@orionpay.com.br`, e os `ACTIVE` do cadastro) com usuário, conta no razão, taxa de débito e M terminais `E2E-<lojista>-<n>`; cartões no simulador por perfil (normal, saldo baixo, "não honrar", fraude), faixa `43508799000000xx`, com o `daily_spent` zerado.
2. **Vendas** pela API do merchant-service, por terminal, com produto, valor e cartão sorteados (semente fixa).
3. **Compensação:** `POST /jobs/launch/outgoing-clearing` no interchange.
4. **Visa:** `gateway-visa/tools/base2/liquidacao.py` devolve o TC 50 na pasta de entrada do interchange, com divergências injetadas (1 venda omitida, 1 com valor alterado, 1 RRN desconhecido, por padrão). O roteiro passa `--dias-liquidacao 1`: sem ele a Visa simulada segue o prazo real (débito no dia, crédito em 27 dias corridos) e agenda os arquivos de crédito.
5. **Conciliação:** espera o interchange processar o arquivo.
6. **Passagem do tempo:** a 1ª parcela das vendas do teste passa a vencer agora (`UPDATE` em `ops.settlement_entry`, só destas vendas).
7. **Liberação:** espera o settlement-service pagar (job a cada minuto) e mais um ciclo, para confirmar que as divergentes continuam paradas.
8. **Saque** PIX de até R$ 10,00 do lojista de teste.
9. **Conferência:** uma linha por venda com o estado em cada camada (merchant, switch, compensação, liquidação, parcela, crédito no razão) e as checagens abaixo. Sai com código 1 se alguma falhar.

| Checagem | Item |
|---|---|
| Toda aprovada tem RRN e está no switch | FIN-12 |
| Toda aprovada foi para a compensação; nenhuma negada | FIN-14 |
| MATCHED = aprovadas − omitidas − alteradas; DISPUTED = alteradas; UNMATCHED_VISA = desconhecidas | FIN-15 |
| Parcela paga só nas MATCHED; paradas nas divergentes e nas sem liquidação | FIN-13 |
| Um crédito no razão por parcela paga; journals balanceados | ADR 0001, ADR 0003 |
| Saldo de cada lojista = parcelas pagas − saque | ADR 0001, ADR 0002 |

## Como rodar

Serviços no ar (ver "Teste ponta a ponta" no `AGENTS.md`): gateway-visa (8889), switch (50051), SoftHSM (8000), HSM de PIN (15001), merchant-service (8085, profile `local`), settlement-service, interchange (8097, profile `local`, **rodando da raiz do repositório**, onde ficam `outbox/` e `data/inbox/`), RabbitMQ e Redis. O cadastro do lojista de teste precisa existir.

```bash
PGPASSWORD=... E2E_PASSWORD=<senha do contato@orionpay.com.br> \
  python -I tools/e2e/ciclo_bandeira.py --lojistas 3 --terminais 2 --vendas 4
```

Opções: `--omitir`, `--alterar-valor`, `--desconhecidas` (divergências da Visa), `--seed`. Variáveis: `PGHOST`, `PGUSER`, `MERCHANT_URL`, `INTERCHANGE_URL`, `INTERCHANGE_DIR`, `GATEWAY_VISA_DIR` (padrão: pastas irmãs deste repositório).

## O que o roteiro não cobre

- Estorno na rede (FIN-17) e chargeback (FIN-18).
- Parcelas além da 1ª: a Visa liquida a venda inteira (simplificação da ADR 0004); as demais parcelas são pagas quando vencerem, pela mesma regra.
- O SoftPOS (app Android): as vendas entram direto pela API do merchant-service.

## Estorno (FIN-17)

`estorno.py` faz uma venda de verdade (merchant-service → switch → simulador), estorna pelo endpoint do portal e confere
cada camada: venda `REVERSED`, parcelas canceladas, `0400` no switch, venda marcada como estornada no emissor e o cartão
devolvido uma vez só. Depois confere que o estorno repetido e o de venda já compensada são recusados.

Precisa do gateway-visa (com `db/02_estorno_casado.sql` aplicado no `visanet-db`), do switch, do HSM e do
merchant-service. Usa um cartão próprio do teste (`435087990000099x`, criado ou reposto com R$ 10.000).

```bash
PGPASSWORD=... E2E_EMAIL=lojista@... E2E_PASSWORD=... python -I tools/e2e/estorno.py --terminal POS-ATACADO-01
```
