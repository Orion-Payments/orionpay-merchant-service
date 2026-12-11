# Backlog: ajustes da análise técnica (2026-11-25, banco de dados em 2026-12-02)

Prioridades: **P0** = bloqueante (risco financeiro/segurança) · **P1** = alto · **P2** = médio · **P3** = melhoria.
Tamanho: **P** (≤ 0,5 dia) · **M** (1–2 dias) · **G** (3+ dias).

Cada item segue a mesma estrutura: **Problema → O que fazer → Critérios de aceite**. Escreva o teste que reproduz o problema antes de corrigir.

---

## Épico 1: Autorização por lojista (IDOR)

Regra geral: o `merchantId` vem **sempre do token JWT** (`SecurityContextService.getCurrentMerchantId()`), nunca do corpo, da URL ou de um header.

### SEC-01 · Saque usa `merchantId` do corpo · P0 · P ✅
- **Problema:** `WithdrawController.java:36` lê o `merchantId` do token e o ignora. `WithdrawMoneyUseCase` usa `request.merchantId()`, então um lojista consegue sacar o saldo de outro.
- **O que fazer:** remover `merchantId` de `WithdrawRequest`, mudar a assinatura para `execute(UUID merchantId, WithdrawRequest, String idempotencyKey)` e passar o id do token. Adicionar `@Valid` no `@RequestBody`.
- **Critérios de aceite:**
  - [x] Teste de controller: lojista A autenticado envia payload com o id de B → o débito ocorre na conta de A (ou 4xx), nunca na de B. (`MerchantOwnershipSecurityTest`, `WithdrawMoneyUseCaseTest`)
  - [x] `WithdrawRequest` sem o campo `merchantId`; a collection do Postman foi atualizada.
  - [x] Teste de integração (Testcontainers) conferindo que o saldo de B não muda (`WithdrawMoneyUseCaseIntegrationTest.sec01_withdrawalByMerchantA_neverTouchesMerchantB`).

### SEC-02 · Autorização de transação usa `merchantId` do corpo · P0 · M
- **Problema:** `POST /transactions/authorize` aceita qualquer `merchantId`.
- **O que fazer:** definir quem chama este endpoint: o lojista (usar o id do token) ou o terminal/POS. No caso do terminal, validar que o `terminalSn` pertence ao lojista e criar uma role/credencial própria. Remover `merchantId` do `TransactionRequest` ou validar que ele é igual ao do token.
- **Critérios de aceite:**
  - [x] Quem chama é o lojista pelo terminal (SoftPOS loga com o usuário do lojista). `merchantId` saiu do `TransactionRequest`; o lojista vem do token. Teste: token de A com `merchantId` de B no corpo → autoriza para A (`MerchantOwnershipSecurityTest`).
  - [x] Teste: `terminalSn` de outro lojista ou inexistente → 403; terminal inativo → recusado, sem chamar o switch (`AuthorizeTransactionUseCaseTest`).

### SEC-02a · Terminal lido do banco sem dono e sem status · P0 · P
- **Problema:** o `TerminalMapper` (MapStruct) montava o `Terminal` com `merchantId` nulo e status `INACTIVE` (forçado pelo construtor); o `toEntity` ignorava o dono. Com a validação do SEC-02, toda venda era recusada. Encontrado no teste ponta a ponta com os quatro serviços (2026-12-03); os testes unitários usavam mock.
- **Critérios de aceite:**
  - [x] `Terminal.restore(...)` e mapeamento manual nos dois sentidos (`TerminalMapperTest`).
  - [x] Venda real aprovada pelo SoftPOS → merchant-service → switch → simulador.

### SEC-03 · Endpoints com `{id}` do lojista na URL · P0 · M
- **Problema:** não há verificação de dono em:
  - `GET  /merchants/{id}/anticipation/available`
  - `GET  /merchants/{id}/anticipation/pricing`
  - `POST /merchants/{id}/anticipation/execute`
  - `GET  /merchants/{id}/agenda`
  - `POST /dashboard/{merchantId}/rebuild-summary`
- **O que fazer:** criar um helper único, por exemplo `SecurityContextService.assertOwnership(UUID)` ou um `@PreAuthorize("@ownership.check(#id)")`, e aplicar em todos esses endpoints. Restringir `rebuild-summary` a `ROLE_ADMIN`. Unificar a regra que hoje está duplicada à mão no `DashboardController.getSummary`.
- **Critérios de aceite:**
  - [x] Um teste de 403 por endpoint (token de A, URL com o id de B). (`MerchantOwnershipSecurityTest`, via `SecurityContextService.assertCanAccessMerchant`)
  - [x] ~~`ROLE_ADMIN` continua acessando qualquer lojista~~ Decisão (2026-12-02): o admin **não** acessa este serviço; o controle dele fica no app de backoffice. `/api/v1/**` exige `ROLE_MERCHANT` no `SecurityConfig` e o `rebuild-summary` foi removido.

### SEC-04 · Detalhe de liquidação sem verificação de dono · P0 · P
- **Problema:** `GET /merchants/agenda/{settlementId}/detail` devolve o detalhe de qualquer liquidação.
- **O que fazer:** filtrar `findDetailById` também pelo `merchantId` do token e devolver 404 quando a liquidação não pertence a ele.
- **Critérios de aceite:**
  - [x] Teste: `settlementId` de B acessado com o token de A → 404. (`MerchantOwnershipSecurityTest`; filtro no SQL provado em `JpaSettlementEntryRepositoryTest` com Postgres real)

### SEC-05 · Envio de comprovante usa o header `X-Merchant-Id` · P0 · P ✅
- **Problema:** `TransactionEmailController` confia em um header que o cliente controla.
- **O que fazer:** remover o header e usar o id do token. Validar o e-mail com `@Email` e `@Valid`. Avaliar rate limit para o endpoint não virar disparador de spam.
- **Critérios de aceite:**
  - [x] Teste: transação de B com o token de A → 404/403. (o header de B é ignorado; o `GetTransactionDetailUseCase` já filtrava por `findByIdAndMerchantId` → 404)
  - [x] Requisição sem header funciona normalmente. E-mail validado com `@NotBlank` + `@Email`.
  - [x] Rate limit no envio de comprovante: 3 por transação e 10 por lojista, por hora (Redis), com resposta 429; se o Redis estiver fora, o envio passa com alerta (`ReceiptRateLimiter`, `ReceiptRateLimiterTest` com Redis real).

### SEC-09 · Saque vai para a chave PIX que o cliente mandar · P0 · M
- **Problema:** `WithdrawMoneyUseCase` usa `request.pixKey()`, informada no corpo da requisição, como destino do saque. A conta cadastrada do lojista (`ops.merchant_bank_account`, `BankAccountEntity`) não é consultada. Qualquer um com o login do lojista manda o saldo para qualquer chave. No teste ponta a ponta de 05/12/2026 o saque foi aceito com o e-mail do lojista como chave. Hoje o PIX é simulado (FIN-20), então o dinheiro não sai; com o PIX real, o risco é imediato.
- **O que fazer:** o destino é sempre a conta ou chave PIX cadastrada e verificada do lojista (titularidade = CNPJ/CPF do lojista). Remover `pixKey` do `WithdrawRequest` (ou aceitar só para conferir com a cadastrada). Troca de conta de destino com fluxo próprio: confirmação fora do portal e carência antes do primeiro saque para a conta nova.
- **Critérios de aceite:**
  - [ ] Teste: saque com outra chave no corpo vai para a conta cadastrada (ou é recusado); a chave enviada nunca chega ao `PaymentServicePort`.
  - [ ] Lojista sem conta cadastrada e verificada não saca (erro de negócio claro, sem débito no razão).
  - [ ] O `accounting.payout` grava a conta de destino usada.

---

## Épico 2: Consistência financeira

### FIN-01 · Os `@Transactional` do saque não têm efeito (chamada interna) · P0 · M ✅
- **Problema:** `reserveFunds`, `confirmPayout` e `failPayout` são chamados via `this.`, então o proxy do Spring é ignorado e cada repositório faz commit sozinho. Se o débito passar e o `save` do payout falhar, o saldo é perdido.
- **O que fazer:** extrair esses métodos para um bean separado (ex.: `PayoutLedgerService`), mantendo a chamada externa ao PIX **fora** da transação. Remover o `@Transactional` do `LedgerRepositoryAdapter.deductBalanceAtomic`/`saveEntry` para que eles participem da transação de quem chama (usar `Propagation.MANDATORY` onde fizer sentido).
- **Critérios de aceite:**
  - [x] Teste de integração (Testcontainers): forçar falha no `payoutRepository.save` → o saldo **não** muda e não sobra `ledger_entry` órfã (`WithdrawMoneyUseCaseIntegrationTest`; antes: saldo 1000 → 700 sem saque).
  - [x] O comentário "Rollback automático" passa a ser verdadeiro: operações de saldo no `WithdrawalLedgerService` (bean separado, transação real); `deductBalanceAtomic` com `Propagation.MANDATORY`; PIX fora da transação.

### FIN-02 · O estorno de saque com falha não é atômico · P0 · P ✅
- **Problema:** `failPayout` faz `account.credit()` + `saveAccount()` (ler-alterar-gravar), o que gera race condition.
- **O que fazer:** criar `creditBalanceAtomic(merchantId, amount)` (um `UPDATE … SET balance = balance + :amount`), simétrico ao débito. Garantir que um mesmo payout não seja estornado duas vezes, seja por constraint ou pela checagem de status dentro da mesma transação.
- **Critérios de aceite:**
  - [x] Teste concorrente: N estornos em paralelo para payouts diferentes → saldo final correto (antes: 5 estornos de R$ 100, só 1 entrava; agora `creditBalanceAtomic`).
  - [x] Chamar `failPayout` duas vezes no mesmo payout → crédito aplicado uma única vez (linha do saque travada com `FOR UPDATE` + checagem de status; chave `CREDIT:<id>`).

### FIN-03 · Transações negadas não são gravadas · P1 · P
- **Problema:** em `AuthorizeTransactionUseCase`, o `save()` da transação negada sofre rollback porque logo depois uma `DomainException` é lançada dentro do `@Transactional`.
- **O que fazer:** usar `@Transactional(dontRollbackOn = DomainException.class)` ou gravar a negada em `REQUIRES_NEW`. Trocar para `org.springframework.transaction.annotation.Transactional` (ver ARQ-03).
- **Critérios de aceite:**
  - [x] Teste de integração: switch devolve código ≠ "00" → a transação existe no banco com status DECLINED e o motivo (`refusal_reason`, `AuthorizeTransactionUseCaseIntegrationTest`). Confirmado também no teste ponta a ponta de 2026-12-03.
  - [x] Falha de comunicação com o switch → também fica gravada.
  - Implementação: `TransactionDeclinedException` (não desfaz a transação; as demais `DomainException` desfazem) e Spring `@Transactional`. Migração: `database/migration_fin03_refusal_reason.sql`.

### FIN-04 · Corrida na checagem de saque em andamento · P1 · P ✅
- **Problema:** `checkActiveWithdrawals` roda antes do lock e fora de transação. Duas requisições com chaves de idempotência diferentes passam as duas.
- **O que fazer:** criar um índice único parcial no banco, por exemplo `CREATE UNIQUE INDEX ux_payout_active ON payout(merchant_id) WHERE status IN ('PENDING','WAITING_BANK_CONFIRMATION')`, e traduzir a violação para `ACTIVE_WITHDRAWAL`. Ou usar `SELECT … FOR UPDATE` na `ledger_account` dentro do `reserveFunds`.
- **Critérios de aceite:**
  - [x] Teste concorrente: 2 saques simultâneos do mesmo lojista → só 1 é criado, um débito só, o outro recebe `ACTIVE_WITHDRAWAL` (`WithdrawMoneyUseCaseIntegrationTest.fin04_twoSimultaneousWithdrawals_onlyOneIsCreated`; antes: 2 saques).
  - [x] Migração: `db/migration/V8__saque_ativo_unico.sql` (índice `ux_payout_active_per_merchant`; Flyway, DB-03). O `WithdrawalLedgerService.reserve` grava o saque na hora (`flush`) e traduz a violação; a reserva inteira é desfeita e a chave de idempotência é liberada.

### FIN-05 · Chave de idempotência presa após timeout do PIX · P1 · P ✅
- **Problema:** no caminho `WAITING_BANK_CONFIRMATION` a chave fica em `PROCESSING` por 24h, e o retry do cliente recebe "já está sendo processada".
- **O que fazer:** gravar um status `PENDING_CONFIRMATION` no Redis com a resposta 202, para que o retry receba o mesmo 202. Criar um job de reconciliação que consulta o banco/PSP e finaliza o payout com crédito ou confirmação.
- **Critérios de aceite:**
  - [x] Retry com a mesma chave após timeout → 202 com o mesmo corpo, sem novo PIX nem novo débito (`WithdrawRetryAfterTimeoutIntegrationTest`, Postgres e Redis reais, pelo controller; antes: 400 "Existe um saque em andamento"). A chave guarda o id do saque: quando o payout resolve, a repetição recebe 200 (confirmado) ou `PAYOUT_FAILED` (estornado). A chave passou a ser conferida antes da checagem de saque em andamento.
  - [x] O job de reconciliação tem teste: `stuckWithdrawalJob` no orionpay-merchant-payout (`ResolveStuckWithdrawalsIT`), dono único dos saques presos (ADR 0002).

### FIN-09 · Saque não grava o id do PIX no banco · P1 · P ✅
- **Problema:** `accounting.payout.external_reference` fica vazio, então o payout não tem como consultar o banco sobre um saque preso; a consulta hoje é simulada (ADR 0002).
- **O que fazer:** gravar o end-to-end id / txid devolvido (ou gerado para) o PIX em `external_reference` antes de chamar o banco, e usar esse id na consulta do payout.
- **Critérios de aceite:**
  - [x] Saque grava `external_reference` (id fim a fim do PIX, `PixEndToEndIdGenerator`, ISPB em `orionpay.pix.ispb`) antes do PIX e envia o mesmo id.
  - [x] Payout consulta o banco por esse id (orionpay-merchant-payout #4); saque sem id fica esperando com alerta para resolução manual. A consulta continua simulada enquanto o PIX for mock.

### FIN-10 · Parcela antecipada sem o lote da antecipação · P2 · P
- **Problema:** o `PrepaymentUseCase` gera um `batchId` por pedido e o cita na descrição dos lançamentos, mas não grava `ops.settlement_entry.prepayment_batch_id`. No teste ponta a ponta de 04/12/2026 a parcela ficou `ANTICIPATED` com o lote vazio.
- **O que fazer:** gravar o `prepayment_batch_id` na parcela, na mesma transação.
- **Critérios de aceite:**
  - [ ] Teste: parcela antecipada tem `prepayment_batch_id` igual ao lote citado no `ledger_entry`.

### FIN-11 · Saldo comparava available_at com o relógio do banco · P1 · P ✅
- **Problema:** `available_at` é gravado com o relógio da aplicação, mas as somas do razão (saldo do dashboard, checagem do estorno, a receber) comparavam com `NOW()`/`CURRENT_TIMESTAMP` do banco. Com o relógio do banco atrasado, um crédito "disponível agora" (ex.: antecipação) ficava fora do saldo até os relógios se cruzarem. Achado pelo teste do FIN-08, que oscilava: o Postgres do Docker anda ~1 s atrás do Windows.
- **Critérios de aceite:**
  - [x] As quatro consultas recebem `:now` da aplicação (`LedgerRepositoryAdapter`).
  - [x] `PrepaymentUseCaseIntegrationTest` estável (3 rodadas seguidas).

### FIN-06 · Idempotência não separa lojistas · P2 · P
- **Problema:** a chave `idemp:{key}` é global, então lojistas diferentes podem colidir ou ler a resposta um do outro.
- **O que fazer:** usar o prefixo `idemp:{operacao}:{merchantId}:{key}`.
- **Critérios de aceite:**
  - [ ] Teste: a mesma chave usada por A e B gera dois processamentos independentes.

### FIN-07 · Duas fontes de verdade para o saldo · P2 · G
- **Decisão:** ADR 0001 (o saldo é só dinheiro liberado). Falta o job de conciliação.
- **Problema:** a coluna `ledger_account.balance` e a soma de `ledger_entry` podem ficar diferentes.
- **O que fazer:** escrever um ADR definindo qual é a fonte oficial (recomendação: `balance` como cache materializado, atualizado na mesma transação das entries). Criar uma query/job de conciliação que alerta quando houver diferença.
- **Critérios de aceite:**
  - [ ] ADR registrado em `docs/adr/`.
  - [ ] Job de conciliação que loga/alerta divergências.
- Caso concreto já corrigido: FIN-08.

### FIN-08 · Taxa de antecipação descontada duas vezes no saldo calculado pelo razão · P1 · P ✅
- **Problema:** o `PrepaymentUseCase` lança o `PREPAYMENT_CREDIT` já líquido da taxa e grava o `PREPAYMENT_FEE` só como registro. As duas somas do razão (`getBalances`, usada pelo dashboard, e `calculateRealAvailableBalance`, usada na checagem de saldo do estorno) subtraíam o `PREPAYMENT_FEE` de novo. No teste ponta a ponta de 04/12 a conta tinha R$ 287,41 e o dashboard mostrava R$ 286,81.
- **Critérios de aceite:**
  - [x] `PREPAYMENT_FEE` fora das duas somas, com comentário no `EntryType`.
  - [x] Teste com Postgres real: depois de antecipar, a conta, a soma do estorno e o dashboard mostram o mesmo saldo (`PrepaymentUseCaseIntegrationTest`).

### Ciclo com a bandeira (ADR 0004)

Levantamento de 05/12/2026: a venda ia até a agenda e o saque, mas o lado da bandeira não fechava. O arquivo de compensação ficava parado, nenhum arquivo de liquidação voltava, a conciliação era um stub e o dinheiro era liberado só pela data da parcela.

### FIN-12 · Venda sem o RRN da bandeira · P1 · P ✅
- **Problema:** o switch devolve o RRN (DE 37) no `nsu_brand` do `AuthorizeResponse` e o `AcquiringSwitchGrpcAdapter` o lê, mas `core.transaction` não tem a coluna e o valor se perde. Sem RRN a liquidação da Visa não casa com a venda.
- **O que fazer:** migration com `core.transaction.rrn` e gravar o `nsuBrand` na aprovação.
- **Critérios de aceite:**
  - [x] Teste com Postgres real: venda aprovada grava o RRN devolvido pelo switch (`AuthorizeTransactionUseCaseIntegrationTest`). Migration `V9__transaction_rrn.sql`, com índice por RRN + código de autorização.
  - [x] Venda aprovada sem RRN continua sendo gravada (RRN é opcional na autorização; só a conciliação depende dele).

### FIN-13 · Parcela liberada sem a bandeira ter pago · P0 · M ✅
- **Problema:** o settlement-service credita a parcela quando a data prevista chega, sem saber se a Visa liquidou a venda. Venda não liquidada seria paga com dinheiro da casa.
- **O que fazer:** o job só paga parcela de venda com liquidação `MATCHED` em `visa_interchange.visa_settlement_master` (ADR 0004), com o interruptor `app.settlement.require-brand-settlement`.
- **Critérios de aceite:**
  - [x] Teste com Postgres real: parcela vencida sem liquidação fica `SCHEDULED`; com `MATCHED`, é paga; com `DISPUTED` ou `UNMATCHED_VISA`, fica `SCHEDULED` (`SettlementJobIntegrationTest`, orionpay-merchant-settlement #5).
  - [x] Com o interruptor desligado, paga só pela data (`SettlementJobWithoutBrandGateTest`).

### FIN-14 · Dois geradores de compensação e venda alterada por outro serviço · P1 · M ✅
- **Problema:** o interchange tem dois jobs de compensação. Um lê `switch.transactions` e roda na subida; o outro lê `core.transaction` e grava `status = 'SETTLEMENT_SENT'` na venda do merchant-service. Nenhum leva o RRN.
- **O que fazer:** um gerador só, lendo `core.transaction`, com RRN e código de autorização no arquivo, registrando o envio em `visa_interchange.visa_clearing_presentation`, sem tocar a venda, agendado no corte do dia.
- **Critérios de aceite:**
  - [x] Teste: venda aprovada entra no arquivo uma vez; rodar de novo não a reenvia; venda estornada não entra; o status da venda não muda (`CompensacaoJobTest`, orionpay-interchange-visa #2).

### FIN-15 · Conciliação com a bandeira era um stub · P0 · M ✅
- **Problema:** o `InternalTransactionAdapter` do interchange não consultava o banco e devolvia uma transação inventada (R$ 150,00). O job de liquidação também não lia RRN nem código de autorização, não registrava o arquivo e não gravava o `reconciliation_status`.
- **O que fazer:** ler o TC50 com RRN e código de autorização, casar com `core.transaction` e gravar `MATCHED`/`DISPUTED`/`UNMATCHED_VISA` e o id da venda.
- **Critérios de aceite:**
  - [x] Teste com Postgres real: liquidação com RRN e valor iguais → `MATCHED` com o id da venda; valor diferente → `DISPUTED`; RRN desconhecido → `UNMATCHED_VISA` (`LiquidacaoJobTest`, orionpay-interchange-visa #3).
  - [x] O mesmo arquivo processado duas vezes não duplica a liquidação; trailer que não confere não concilia nada.

### FIN-16 · Ninguém faz o papel da Visa na compensação · P1 · M ✅
- **Problema:** o `gateway-visa` simula só a autorização. Nenhum componente lê o arquivo de compensação e devolve a liquidação.
- **O que fazer:** simulador Base II no `gateway-visa` que lê o arquivo de compensação e escreve o TC50 na entrada do interchange, com divergências injetáveis.
- **Critérios de aceite:**
  - [x] Teste: arquivo com N vendas gera TC50 com N liquidações, totais no trailer e intercâmbio calculado; divergências injetadas aparecem no TC50 (`tools/base2`, gateway-visa #5).

### FIN-17 · Estorno não chega à rede · P2 · G
- **Problema:** o `/refund` só altera o banco do merchant-service; o proto do switch só tem `AuthorizeTransaction`. O switch manda `0420` quando a rede cai, mas o `gateway-visa` só aceita `0400` e responde `06`.
- **O que fazer:** RPC de estorno no switch (ISO `0400`), chamada pelo `RefundTransactionUseCase`; `gateway-visa` aceitando `0420`.

### FIN-18 · Sem fluxo de chargeback · P2 · G
- **Problema:** `core.chargeback` e as tabelas `visa_dispute_*` existem, mas nenhum fluxo as usa.

### FIN-19 · Teste ponta a ponta do ciclo com a bandeira · P1 · M ✅
- **O que fazer:** roteiro versionado (`tools/e2e`) que vende por vários lojistas e terminais, roda compensação, liquidação, conciliação, liberação e saque, e confere cada venda em todas as camadas.
- **Critérios de aceite:**
  - [x] Relatório com uma linha por venda e o estado em cada camada; rodada com divergência que não libera dinheiro (`tools/e2e/ciclo_bandeira.py`; rodada de 05/12/2026: 3 lojistas × 2 terminais, 24 vendas, 15/15 checagens).

### FIN-20 · O saque não transfere dinheiro: o PIX é simulado · P1 · G
- **Problema:** a única implementação do `PaymentServicePort` é o `MockPaymentServiceAdapter`, que só escreve no log e devolve sucesso. O saque debita o razão e marca o payout como concluído, mas nenhum dinheiro sai. A consulta de saque preso do orionpay-merchant-payout também é simulada (FIN-09). Não existe conta de liquidação da casa num banco: `HOUSE_PAYOUT` é só uma conta contábil.
- **O que fazer:** integrar um banco ou PSP de PIX (envio com o id fim a fim que o saque já gera, consulta de status para o payout, webhook ou polling de confirmação e de devolução), com credenciais por variável de ambiente (SEC-07) e Resilience4j. Definir a conta de liquidação da casa de onde sai o dinheiro e conciliar o extrato dela com `HOUSE_PAYOUT`. Depende de contrato com o banco/PSP e do SEC-09 (destino fixo) antes de ligar em qualquer ambiente com dinheiro real.
- **Critérios de aceite:**
  - [ ] Adapter real do `PaymentServicePort` atrás de configuração; o mock só no profile `local`/testes.
  - [ ] Payout consulta o status real pelo id fim a fim (timeout, devolução, falha).
  - [ ] Conciliação diária do extrato da conta da casa com os saques do razão, com alerta de diferença.

---

## Épico 3: Dados sensíveis e segredos

### SEC-06 · PAN completo trafega em claro via gRPC · P0 · G ✅
- **Problema:** `AuthorizeTransactionUseCase.toAuthorizationRequest` envia `request.cardNumber()` com `negotiation-type: plaintext` para um IP fixo no código. O DTO ainda aceita CVV.
- **O que fazer:**
  - Ligar TLS (mTLS de preferência) no canal gRPC e tirar o endereço do yml (via variável de ambiente).
  - Avaliar se o PAN deveria chegar já cifrado do POS (o `EncryptionService` com RSA já existe) e ser repassado sem decifrar, ou trocado por um token.
  - Garantir que PAN e CVV nunca sejam gravados nem logados (auditar `toString` dos records e logs de exceção).
  - Fazer o `TransactionRequest.toString()` mascarar `cardNumber`, `cvv` e `pinBlock`.
- **Critérios de aceite:**
  - [x] Canal gRPC com TLS em todos os profiles, exceto `local`: endereço, CA e nome do certificado por ambiente (`SWITCH_GRPC_ADDRESS`, `SWITCH_GRPC_TRUST_CERT`, `SWITCH_GRPC_AUTHORITY`); switch com `grpc_tls` (switch PR #3). Validado com venda real por TLS (`GrpcChannelConfigTest`).
  - [x] Teste: `TransactionRequest.toString()` e `Authorization.Request.toString()` não contêm PAN, CVV nem PIN block (`CardDataLeakTest`); o log do envio ao switch não contém o PAN (antes logava o JSON inteiro da requisição gRPC, com o PAN, a cada venda).
  - [x] Nenhuma coluna guarda o PAN completo (conferido no schema de 2026-12-04: só `card_bin` e `card_last_four`). Fica em aberto avaliar PAN cifrado desde o POS ou token (decisão de produto).

### SEC-07 · Segredos com valor padrão no `application.yml` · P1 · P ✅
- **Problema:** JWT secret, senhas do banco e do RabbitMQ, senha de monitoramento e e-mail do SMTP estão commitados.
- **O que fazer:** remover os valores padrão do `application.yml` (a aplicação deve falhar se não estiverem definidos) e deixá-los só em `application-local.yml`. **Rotacionar** o JWT secret, porque o atual está público no histórico do git.
- **Critérios de aceite:**
  - [x] Subir sem `JWT_SECRET` no profile padrão → a aplicação não inicia ("JWT_SECRET não definido", conferido com o jar; `JwtSecretRequiredTest`). Antes subia: o Spring deixava `${JWT_SECRET}` como texto literal no segredo. Também barra segredo com menos de 32 bytes (HS256).
  - [x] Novo secret gerado e o antigo invalidado: o JWT secret local é novo e aleatório (só no `application-secrets.yaml`, ignorado pelo git); tokens assinados com o antigo deixam de valer. Os segredos também saíram do `application-local.yml` (em vez de ficar nele, como o item sugeria: o repositório é público).
  - Produção: definir um `JWT_SECRET` novo; nunca reaproveitar valores que já foram ao GitHub. O e-mail do SMTP (`username`) continua no yml: não é segredo.

### SEC-08 · CORS inconsistente · P2 · P
- **Problema:** `@CrossOrigin("*")` no `DashboardController` e `@CrossOrigin` no `AuthController`, enquanto o `SecurityConfig` é restrito.
- **O que fazer:** remover os `@CrossOrigin` dos controllers e tornar as origens configuráveis por propriedade.
- **Critérios de aceite:**
  - [ ] Nenhum `@CrossOrigin` no código.
  - [ ] Origens definidas em `cors.allowed-origins`.

### SEC-10 · Dados do cartão em claro do terminal até a API · P1 · G
- **Problema:** o SoftPOS (`frontend/orionpay-merchant-softpos`, repositório `franciscoaraujo/franciscoaraujo-orionpay-merchant-softpos`) envia número do cartão, validade e CVV em JSON para `POST /api/v1/transactions/authorize`, por HTTP sem TLS (`ApiConfig.kt`: `BASE_URL = "http://..."`; `AndroidManifest.xml`: `usesCleartextTraffic="true"`). Numa venda por aproximação o CVV nem existe: o app manda `"000"` (`HttpPaymentGatewayAdapter.kt:55`). Sem o criptograma do chip, manda `"0000000000000000"` (`:60`), e o merchant-service aceita: o `TransactionRequestValidator` só confere que o campo não está vazio, e ninguém valida o criptograma (ARQC) no emissor ou no HSM. O contrato da API (`TransactionRequest`) foi desenhado para receber o PAN aberto.
- **O que fazer:**
  - TLS obrigatório entre terminal e API (sem cleartext no app; certificado fixado no SoftPOS);
  - cartão protegido desde o terminal: PAN e trilha cifrados (DUKPT ou chave de sessão do HSM) e PIN só como PIN block; o merchant-service repassa ao switch sem abrir;
  - sem CVV em venda presencial; criptograma obrigatório e repassado no DE 55 para validação do emissor;
  - recusar venda CHIP/CONTACTLESS com criptograma ausente ou zerado.
- **Critérios de aceite:**
  - [ ] O app não fala HTTP sem TLS (cleartext desligado).
  - [ ] O merchant-service não recebe PAN em claro do terminal; nenhum PAN completo em log, banco ou corpo de requisição registrado.
  - [ ] Teste: venda CONTACTLESS com criptograma `0000000000000000` é recusada.
- **Achado em 06/12/2026 (SoftPOS em uso, `AndroidStudioProjects/maquinha_simulate`, branch `develop`):** o app grava no log do Android (tag `ORION_TX`) o corpo inteiro da venda, com número completo do cartão, trilha 2 e PIN block. Qualquer app com acesso ao logcat, ou um relatório de bug, leva esses dados. O switch também grava PAN completo e PIN block em nível debug (`Worker HSM`).
  - [ ] Nenhum PAN completo, trilha ou PIN block em log do app, do switch ou do simulador (mascarar como no merchant-service).
- **Nota:** é pré-requisito de certificação PCI (PCI DSS e, para o SoftPOS, PCI MPoC) e da homologação com a bandeira.

### SEC-11 · Compensação sem o número do cartão · P1 · G
- **Problema (08/12/2026, layout Base II):** o TC 05 do Base II leva o número completo da conta (posições 5-20) e o emissor
  casa a venda por ele. A OrionPay não guarda o PAN em lugar nenhum (só BIN e 4 últimos, bom para o escopo PCI), então o
  interchange manda a conta **mascarada** (BIN + zeros + 4 últimos). Funciona com o simulador, que acha a venda pelo
  ARN. O sistema de compensação certificado usado como referência do layout (08/12/2026) também apresenta a conta
  mascarada, então pode haver arranjo em que a Visa aceita; isso precisa ser confirmado na certificação (SIM-15) antes
  de decidir guardar o PAN.
- **O que fazer:** decidir entre guardar o PAN cifrado (chave do HSM, DUKPT/chave de dados, nunca em claro em log, banco
  ou memória além do necessário) ou um token de rede/cofre que o interchange troque pelo PAN só na hora de gerar a
  compensação. O switch é quem vê o PAN na autorização: é ele (ou um cofre separado) que guarda, não o
  merchant-service. Registrar a decisão em ADR, com o impacto no escopo PCI DSS.
- **Critérios de aceite:**
  - [ ] Confirmar com a Visa se a conta mascarada é aceita no arranjo da OrionPay (se for, este item vira só o ADR).
  - [ ] ADR com a decisão (cofre/token × PAN cifrado × conta mascarada) e o escopo PCI resultante.
  - [ ] Compensação com o número completo da conta; nenhum PAN em claro em log, banco ou arquivo fora do outbox.
  - [ ] O arquivo de compensação gerado fica protegido (permissão de pasta, cifra em repouso, apagado depois do envio e
        da confirmação).
- Depende de SEC-10 (dados do cartão protegidos desde o terminal) e do HSM de produção.

---

## Épico 4: Mensageria / Outbox

### MSG-01 · Eventos FAILED nunca são reenviados · P1 · M
- **O que fazer:** adicionar `attempts` e `next_attempt_at` à `outbox_event`, reenviar com backoff exponencial e marcar como `DEAD` após N tentativas, com alerta. Usar publisher confirms no RabbitMQ antes de marcar como `PROCESSED`.
- **Critérios de aceite:**
  - [ ] Teste: RabbitMQ fora do ar → o evento volta a ser publicado quando ele voltar.
  - [ ] Após N falhas o evento fica `DEAD` e é logado como erro.

### MSG-02 · Publicação duplicada com mais de uma instância · P1 · P
- **O que fazer:** buscar os pendentes com `SELECT … FOR UPDATE SKIP LOCKED LIMIT :batch` e processar em lotes pequenos. Ajustar o `fixedDelay` e corrigir o comentário (hoje diz 5 s, mas o intervalo é 500 ms). Documentar que os consumidores precisam ser idempotentes pelo `event.id`.
- **Critérios de aceite:**
  - [ ] Teste de integração com 2 relays em paralelo → cada evento é publicado uma vez.

---

## Épico 5: Build, testes e CI

### BLD-01 · Não compila com o JDK 27 · P1 · P ✅
- **O que fazer:** fixar o JDK 21 (via `maven-toolchains-plugin` ou `maven-enforcer-plugin` com `requireJavaVersion [21,22)`) e documentar isso no README. Opcionalmente, atualizar o Lombok para uma versão compatível com JDK 27.
- **Critérios de aceite:**
  - [x] Com JDK 27 o build mostra uma mensagem clara (enforcer, `requireJavaVersion [21,22)`) em vez do `EndPosTable`. Documentado no `AGENTS.md` (o README não tem seção de build).
  - [x] Com JDK 21, `./mvnw test` passa (173 testes).

### BLD-02 · Testes de integração não são executados · P1 · P ✅
- **O que fazer:** adicionar o `maven-failsafe-plugin` para os `*IT.java` (`SettlementResilienceIT` hoje é ignorado).
- **Critérios de aceite:**
  - [x] `./mvnw verify` roda os ITs (Failsafe; `SettlementResilienceIT`: 3 testes). Até o BLD-03, use `-Djacoco.skip=true`: a meta de 90% quebra o `verify` depois dos ITs.

### BLD-03 · Meta de cobertura irreal (90% exigido, 34% atual) · P2 · P
- **O que fazer:** definir uma meta progressiva (ex.: 40% agora, com aumentos a cada sprint), ou aplicar a regra só ao pacote `domain`.
- **Critérios de aceite:**
  - [ ] `./mvnw verify` passa.
  - [ ] Meta registrada no README.

### BLD-04 · JVM do fork não encerra · P3 · P
- **Problema:** o Surefire avisa que "vai matar a JVM do fork" porque ela demora mais de 30 s para encerrar.
- **O que fazer:** investigar threads não-daemon (Netty/gRPC, `@Scheduled`, Testcontainers) e desligar o scheduler e o canal gRPC no profile de teste.
- **Critérios de aceite:**
  - [ ] O build termina sem esse aviso.

### BLD-05 · Testes que cobrem as falhas acima · P1 · (junto com cada item)
- **O que fazer:** testes de segurança por endpoint (MockMvc + JWT real) e testes de integração com Testcontainers para saque, estorno, negadas e outbox. Os testes que hoje mockam tudo não pegam esses problemas.
- **Critérios de aceite:**
  - [ ] Todo item P0/P1 entregue com o teste que reproduz o problema.

---

## Épico 6: Arquitetura e limpeza

### ARQ-01 · O domínio depende da infraestrutura · P2 · G
- **O que fazer:** mover as interfaces de repositório (`MerchantRepository`, `LedgerRepository`, ...) para `application/ports/output`. Os use cases passam a receber e devolver comandos/modelos de domínio em vez de DTOs REST. Mover o `GlobalExceptionHandler` e o `ErrorResponse` para `infrastructure/adapters/input/rest`. Considerar ArchUnit para garantir a regra.
- **Critérios de aceite:**
  - [ ] Nenhum `import orionpay.merchant.infrastructure` dentro de `domain` (teste ArchUnit).

### ARQ-02 · Erros de digitação e duplicações · P3 · P
- **O que fazer:**
  - Renomear os pacotes `excepion` → `exception` e `reposittory` → `repository`.
  - Remover a duplicação de `TransactionRepository` (há um em `persistence/` e outro em `persistence/reposittory/`).
  - Unificar `MerchantResponse` e `MerchantResponseDto`.
- **Critérios de aceite:**
  - [ ] Build e testes verdes depois da renomeação (fazer num PR isolado, só de rename).

### ARQ-03 · Anotações e logging misturados · P3 · P
- **O que fazer:** padronizar em `org.springframework.transaction.annotation.Transactional` e `@Slf4j`.
- **Critérios de aceite:**
  - [ ] Nenhum `jakarta.transaction.Transactional` nem `@Log4j2` no código.

### ARQ-04 · Estorno desligado responde 500 · P2 · P
- **O que fazer:** até o contrato gRPC suportar estorno, responder **501 Not Implemented** com uma mensagem clara (ou esconder o endpoint). Remover o código comentado; ele continua disponível no histórico do git. Abrir uma história separada para implementar o estorno de verdade.
- **Critérios de aceite:**
  - [ ] `POST /transactions/refund` → 501.
  - [ ] Nenhum bloco comentado no use case.

### ARQ-05 · Observabilidade configurada mas inativa · P2 · P
- **O que fazer:** adicionar `spring-boot-starter-actuator` e `micrometer-registry-prometheus`. Proteger `/actuator/**` com a credencial de monitoramento e trocar `show-details: always` por `when-authorized`.
- **Critérios de aceite:**
  - [ ] `/actuator/health` responde.
  - [ ] `/actuator/prometheus` exige autenticação.

### ARQ-06 · Limpeza de `docs/` e `scripts/` · P3 · P
- **O que fazer:** juntar ou apagar os arquivos `BUGFIX_*`, `*_FIX.md` e `CORREÇÃO_RESUMO.md` (são histórico de debug) e revisar se os `scripts/*.sh` ainda servem. Manter README, arquitetura, API e ADRs.
- **Critérios de aceite:**
  - [ ] `docs/` contém só documentação atual.

### ARQ-07 · Venda negada registrada no log como erro inesperado · P3 · P
- **Problema:** desde o FIN-03 a negativa vira `TransactionDeclinedException`, mas o `catch (Exception)` do `AuthorizeTransactionUseCase` a registra como "Erro inesperado ao autorizar transação", com stack trace. Na carga do teste de 04/12/2026, cada uma das 379 negadas gerou um stack trace.
- **O que fazer:** tratar `TransactionDeclinedException` antes do `catch` genérico, com log em nível INFO/WARN e sem stack trace.
- **Critérios de aceite:**
  - [ ] Venda negada gera uma linha de log com o código de resposta, sem stack trace.

### ARQ-08 · SoftPOS aponta para a porta errada · P2 · P
- **Problema:** o `ApiConfig.kt` do SoftPOS fixa `API_HOST = "192.168.15.187"` e `API_PORT = "8080"`. O merchant-service roda na 8085; a 8080 local é do kafka-ui. Do jeito que está, o app não fala com a API, e por isso as vendas dos testes ponta a ponta entram direto pela API e não pelo app.
- **O que fazer:** endereço da API por configuração de build (`buildConfigField` por flavor: local, homologação, produção), sem IP fixo no código; porta padrão 8085 no flavor local.
- **Critérios de aceite:**
  - [ ] O app de desenvolvimento autoriza uma venda no merchant-service local sem editar código.
  - [ ] Nenhum IP ou porta fixos no código do app.

---

## Épico 7: Banco de dados (avaliação de 2026-12-02)

Detalhes e evidências de cada item em `docs/AVALIACAO_BANCO_DADOS.md`.

### DB-01 · Saldo creditado em dobro · P0 · M
- **Problema:** este serviço credita o `ledger_entry` na autorização e o `orionpay.merchant.settlement` credita de novo no pagamento. O banco não impede crédito repetido.
- **O que fazer:** definir um único dono do crédito (ADR, relacionado a FIN-07); unicidade por referência no `ledger_entry`; estornar o crédito duplicado já gravado com lançamento auditado.
- **Critérios de aceite:**
  - [x] Decisão registrada: `docs/adr/0001-saldo-do-lojista-e-dinheiro-liberado.md` (o saldo é só dinheiro liberado).
  - [x] merchant-service não credita na autorização (`SettlementServiceTest`).
  - [x] Constraint no banco rejeita o segundo lançamento da mesma referência (`reference_key`, `LedgerRepositoryAdapterTest` com Postgres).
  - [x] Saldo do lojista afetado corrigido por lançamento de estorno (`db/migration/V4__estorno_credito_autorizacao_db01.sql`).
  - [x] settlement-service liquida por parcela gravando `reference_key`; o job rodado duas vezes credita cada parcela uma única vez (`SettlementJobIntegrationTest`, branch `fix/db-01-liquidacao-por-parcela` do `orionpay.merchant.settlement`).

### DB-01a · Dois fluxos de antecipação · P0 · P
- **Problema:** `AnticipationService.executeAnticipation` (sem chamador) creditava com referência aleatória, sem checar dono nem status e sem registrar a taxa; o `PrepaymentUseCase` lançava com um lote aleatório, sem travar a parcela, e aceitava parcela `SETTLED`.
- **Critérios de aceite:**
  - [x] Um único fluxo de execução (`PrepaymentUseCase`); `AnticipationService` só consulta e usa o mesmo cálculo (`PrepaymentSimulation`).
  - [x] Lançamentos por parcela (`PREPAYMENT_CREDIT:<id da parcela>`), parcela travada com `FOR UPDATE`, só `SCHEDULED`, parcela de outro lojista → 404.
  - [x] Teste com Postgres: 5 antecipações simultâneas da mesma parcela → um crédito só (`PrepaymentUseCaseIntegrationTest`).

### DB-02 · Saque usa saldo ainda não liquidado · P0 · M
- **Problema:** `deductBalanceAtomic` debita de `ledger_account.balance` sem considerar `available_at`.
- **O que fazer:** sacar só o saldo disponível (lançamentos com `available_at <= now()`), de forma atômica.
- **Critérios de aceite:**
  - [x] Resolvido pelo modelo do ADR 0001: recebível futuro não entra no saldo, então não pode ser sacado.
  - [x] Teste concorrente: saques simultâneos não ultrapassam o disponível (`LedgerRepositoryAdapterTest`).

### DB-03 · Sem migrations versionadas · P0 · G ✅
- **O que fazer:** Flyway com baseline do schema revisado; `ddl-auto` nunca `update`.
- **Critérios de aceite:**
  - [x] Banco vazio + Flyway reproduz o schema; aplicação sobe com `ddl-auto: validate` (`FlywayMigrationTest`: V1 a V5 num Postgres vazio e as 19 entidades validadas). Banco existente: `baseline-on-migrate` (validado no banco local: V1 marcado, V2 a V5 sem alterar dados).

### DB-04 · Contabilidade sem partidas dobradas · P0 · G ✅
- **O que fazer:** journal com ≥ 2 lançamentos e débitos = créditos; `NOT NULL` e `CHECK` em `ledger_entry` (`type`, `amount > 0`, `account_id`).
- **Critérios de aceite:**
  - [x] Teste: journal desbalanceado é rejeitado no COMMIT pela trigger `trg_journal_balanced` (V7, `DoubleEntryMigrationTest`); antecipação e saque gravam journals balanceados no schema real (`PrepaymentUseCaseIntegrationTest`, `WithdrawMoneyUseCaseIntegrationTest`). ADR 0003.
  - [x] Job de conciliação alerta journal desbalanceado (`JournalBalanceAuditJob`, a cada 10 min; teste com journal que contornou a trigger). Histórico anterior à V7 marcado como legado.

### DB-05 · `core.transaction` sem integridade · P0 · M ✅
- **O que fazer:** `NOT NULL` nas colunas obrigatórias, `CHECK (amount > 0 AND net_amount <= amount)`, NSU real do gRPC e unicidade de NSU.
- **Critérios de aceite:**
  - [x] Migration aplicada sem violar os dados existentes (NOT NULL, CHECK, unicidade de NSU): `V6__transaction_integrity.sql`, aplicada no banco local; `TransactionIntegrityMigrationTest`.
  - [x] NSU gravado é o da adquirente, não o código de resposta: contrato gRPC com `nsu_acquirer`, `nsu_brand` e `authorization_code`; venda aprovada sem NSU ou código de autorização é recusada (`AcquiringSwitchGrpcAdapterTest`, `AuthorizeTransactionUseCaseTest`).
  - [x] **Dependência:** o `orionpay-switch-adq` precisa preencher esses campos no `AuthorizeResponse` antes do deploy deste serviço. Atendida (ver o critério seguinte).
  - [x] O `orionpay-switch-adq` devolve NSU (STAN), RRN e código de autorização (PR #1 do switch); o simulador `gateway-visa` devolve DE 37/38 nas aprovações (PR #1 do simulador). Validado no teste ponta a ponta de 2026-12-03.
  - [x] `core.transaction.terminal_id` (FK) preenchido com o terminal validado (o `TransactionRepositoryAdapter` já vinculava pelo serial; teste em `AuthorizeTransactionUseCaseIntegrationTest`). Só as 7 vendas legadas de 30/09/2026 ficaram sem.
  - [x] Unicidade de NSU: escopo terminal + NSU + dia, só para NSU real (6 dígitos, STAN); as vendas legadas com o código de resposta no lugar do NSU ficam fora da regra (`ux_transaction_nsu_terminal_day`). Antes: Hoje o switch usa o STAN (campo 11, 6 dígitos, reinicia) como NSU da adquirente; o campo 38 que ele grava como "NSU da bandeira" é, no ISO 8583, o código de autorização.

### DB-05a · Consultas que leem `core.transaction` sem filtrar status · P2 · P
- **Problema:** desde o FIN-03 as vendas negadas ficam gravadas. `JpaTransactionRepository.getSummaryByPeriod` soma `amount` de todas as transações (inclusive `DECLINED`) e junta a agenda por status antigos (`PENDING`, `SETTLED`); hoje não tem chamador. `JpaDailySummaryRepository.rebuildSummary` também lê `core.transaction` e ficou sem endpoint.
- **O que fazer:** filtrar `status = 'APPROVED'` (e os status atuais da agenda: `SCHEDULED`, `PAID`, `ANTICIPATED`) ou remover as consultas sem uso.

### DB-05b · Transação do merchant sem vínculo com a do switch · P2 · P
- **Problema:** o switch gera um id próprio e o devolve em `AuthorizeResponse.transaction_id`, mas o merchant-service não guarda esse id (`core.transaction.external_reference` fica vazio). Hoje a única ligação entre as duas tabelas é NSU + terminal + horário (o dashboard faz assim). Visto no teste ponta a ponta de 04/12/2026.
- **O que fazer:** gravar o `transaction_id` do switch em `core.transaction.external_reference` (aprovadas e negadas).
- **Critérios de aceite:**
  - [ ] Teste: depois de autorizar, `external_reference` = `transaction_id` devolvido pelo switch.

### DB-06 · Arredondamento de parcelas · P1 · P ✅
- **O que fazer:** alocar o resto dos centavos numa parcela; soma das parcelas == valor da venda.
- **Critérios de aceite:**
  - [x] Teste de propriedade com valores e números de parcelas aleatórios (`SettlementCalculatorTest.installmentsAlwaysAddUpToTheSale`: 20 mil vendas, semente fixa). Garante soma dos brutos == venda, bruto == taxa + líquido em cada parcela, soma dos líquidos == `core.transaction.net_amount` e nada negativo.
  - O resto do bruto já ia para a última parcela; o defeito que sobrava era o líquido arredondado à parte (ex.: 32.046,73 em 7x, MDR 0,98%: parcela 1 com bruto 4.578,10 e taxa 44,86 + líquido 4.533,23). Agora o líquido é bruto − taxa, e a taxa total usa a mesma conta da venda.
  - Dados locais: as 738 vendas com soma diferente são todas anteriores a 01/12/2026 (geradas pelo `database/insert_test_data.sql`/código antigo); as vendas do código atual batem. Não foram corrigidas (dados de teste; correção de histórico financeiro só por lançamento auditado).

### DB-07 · Liquidações vencidas paradas · P1 · M
- **O que fazer:** investigar o job de liquidação (2.570 vencidas em `PENDING`); booleanos `NOT NULL DEFAULT false`; alerta de pendências vencidas.

### DB-08 · FKs faltando · P1 · P
- **O que fazer:** FKs em `payout.merchant_id`, `auth_user.merchant_id`, `refresh_token.user_id`, `chargeback.transaction_id`, `transaction_event.transaction_id`, `transaction_status_projection.transaction_id`, `daily_merchant_summary.merchant_id`, `payout_instruction.merchant_id`.

### DB-09 · Índices faltando · P1 · P
- **O que fazer:** `transaction (merchant_id, created_at)`, `refresh_token (user_id)`, `outbox (status)`, `ledger_entry (account_id)`, `payout (merchant_id, status)`; remover índice duplicado de `backoffice_users (email)`.

### DB-10 · Tipos monetários inconsistentes · P1 · M
- **O que fazer:** padronizar precisão de valores e semântica das taxas (fração × percentual), documentado.

### DB-11 · Status sem domínio · P1 · P
- **O que fazer:** CHECKs em `settlement_entry.status`, `ledger_entry.type`, `outbox.type`, `payout_instruction.status`; alinhar `transaction_event.type` com `transaction.status`.

### DB-12 · Lojistas sem cadastro completo · P1 · M
- **O que fazer:** onboarding cria lojista + conta contábil + usuário na mesma transação; bloquear transação de lojista fora de `ACTIVE`.

### DB-13 · Refresh token em claro · P1 · P
- **O que fazer:** gravar só o hash do token.

### DB-14 · Nome do portador gravado · P2 · P
- **O que fazer:** avaliar necessidade (LGPD); mascarar ou cifrar se mantido.

### DB-15 · Auditoria alterável e usuário superusuário · P1 · P
- **O que fazer:** usuário de aplicação com privilégio mínimo; `audit_log` só `INSERT`/`SELECT`.

### DB-16 · Banco compartilhado entre serviços · P2 · M
- **O que fazer:** um usuário por serviço, com acesso só aos próprios schemas.

### DB-17 · `backoffice_users.password` · P2 · P
- **O que fazer:** confirmar hash e renomear para `password_hash`.

### DB-18 · Datas sem fuso · P2 · M
- **O que fazer:** migrar para `timestamptz`.

### DB-19 · Lojista sem MCC · P1 · P
- **Problema (08/12/2026, layout Base II):** o MCC (Merchant Category Code) vai no TC 05 da compensação (posições
  133-136), define o intercâmbio e é usado pela bandeira em regras e disputas. `core.merchant` não tem MCC: o
  interchange usa um valor de configuração (`orionpay.interchange.visa.baseii.default-mcc`) para todos os lojistas.
- **O que fazer:** coluna `mcc` (4 dígitos) em `core.merchant` por migration, obrigatória no cadastro (onboarding e
  portal), validada contra a lista de MCCs; o interchange lê do lojista e só cai no padrão se faltar (com alerta).
  Lojistas existentes recebem o MCC certo antes de ligar a rede real.
- **Critérios de aceite:**
  - [x] Migration com `core.merchant.mcc` e checagem de formato (V11, 08/12/2026); o cadastro aceita e valida o MCC.
  - [ ] O cadastro **exige** o MCC (hoje opcional: o portal e o onboarding ainda não pedem) e os lojistas existentes
        recebem o MCC certo.
  - [x] Teste: a compensação leva o MCC de cada lojista; lojista sem MCC sai com o padrão e gera alerta
        (interchange `ClearingSaleProcessorMccTest`, `CompensacaoJobTest`). O MCC também vai na autorização (DE 18).

---

## Épico 8: Simulação fiel da VisaNet

A OrionPay não se conecta à Visa real nesta fase: tudo é testado contra o `gateway-visa`. Um teste só prova o que o simulador reproduz com fidelidade. A matriz em `gateway-visa/docs/FIDELIDADE_VISANET.md` mostra, comportamento por comportamento, o que é fiel, simplificado ou falta; cada item abaixo cita as linhas dela. Regra: cada correção muda o simulador **e** a OrionPay juntos, com a fonte da regra registrada na matriz, para os dois lados não errarem do mesmo jeito.

### SIM-01 · Venda em dual message: autorização (0100) e captura na compensação · P1 · G
- **Problema (matriz 1.1, 4.2):** o switch manda `0200` para toda venda e o simulador debita o cartão na autorização. Na VisaNet a venda com cartão é `0100`: o emissor só reserva o valor, e a cobrança acontece na compensação.
- **O que fazer:** o switch manda `0100`; o simulador reserva (saldo disponível cai, débito não); a compensação (TC 05) efetiva o débito; reserva sem captura expira. Estorno antes da captura libera a reserva.
- **Critérios de aceite:**
  - [x] O switch manda `0100` com os campos que a Visa usa (DE 3, 7, 12, 13, 14, 18, 22 n4, 25, 42, 43 e 55 com o
        TLV do chip); o simulador lê e responde `0110` (testes `test_authorization_wire` no switch e
        `test_authorization_0100` no gateway-visa, cada um com os bytes exatos que o outro gera). 08/12/2026.
  - [x] O emissor marca a autorização como reserva (`AUTHORIZED`); a apresentação na compensação a captura
        (`CAPTURED`, com o ARN): batch Base II do visanet-admin-backend. Estorno de venda já capturada é recusado
        com `12` (cabe crédito, TC 06). Conferido ao vivo: venda por aproximação com chip, compensação e captura.
  - [ ] Saldo disponível e saldo contábil separados no cartão simulado (hoje o saldo único cai na autorização, como
        disponível, e a captura só muda o status).
  - [ ] Reserva não capturada expira (ex.: 7 dias) e devolve o disponível.

### SIM-02 · Estorno completo: 0400/0420 com os dados da venda original · P1 · G
- **Problema (matriz 2.1, 2.2):** o simulador devolve saldo no `0400` só pelo PAN e valor; o `0420` recebe `06`, e o DE 90 nem existe no parser. O switch manda o `0420` só com o STAN. O estorno do merchant não chega ao switch (FIN-17, que este item cobre do lado da rede).
- **O que fazer:** DE 90 (dados da venda original) no parser e no switch; o simulador casa o estorno com a venda original e desfaz a reserva ou o débito; `0420` com `0430` e reenvio até confirmação; RPC de estorno no switch chamado pelo `RefundTransactionUseCase`.
- **Critérios de aceite:**
  - [ ] Teste: venda aprovada e estornada devolve o disponível do cartão; estorno de venda inexistente é recusado; `0420` repetido não devolve duas vezes.

### SIM-03 · Mensagem completa da venda e erro de formato · P1 · M
- **Problema (matriz 1.2, 1.3, 1.5):** o switch manda só DE 2, 4, 11, 41, 49, 52; o gRPC do merchant não tem validade, modo de entrada, chip nem estabelecimento. O simulador não exige nenhum campo, e um campo fora do dicionário derruba a mensagem sem resposta (o switch só vê timeout). Validade (`54`) e tentativas de PIN (`75`) não existem.
- **O que fazer:** levar ao switch e à mensagem os campos da venda (DE 3, 7, 12, 13, 14, 22, 25, 35, 42, 43, 49, 55); o simulador valida os obrigatórios e responde `30` para formato inválido ou campo desconhecido; regras de validade e de tentativas de PIN no emissor.
- **Critérios de aceite:**
  - [ ] Teste: mensagem sem campo obrigatório recebe `30`, nunca fica sem resposta; cartão vencido recebe `54`.

### SIM-04 · Chip: criptograma ARQC validado e ARPC devolvido · P1 · G
- **Problema (matriz 1.6):** o DE 55 é ignorado pelo simulador e não é enviado pelo switch; o merchant aceita criptograma zerado (SEC-10).
- **O que fazer:** cartões simulados com chave de criptograma (por cartão); o simulador valida o ARQC (EMV Book 2) e devolve o ARPC; criptograma inválido recebe recusa; o switch leva o DE 55.
- **Critérios de aceite:**
  - [ ] Teste: venda com ARQC válido é aprovada com ARPC; com criptograma zerado ou alterado, recusada.

### SIM-05 · Transaction ID e ARN ligando autorização, compensação e disputa · P2 · M
- **Problema (matriz 1.9):** a conciliação usa RRN + código de autorização; a rede usa o Transaction ID gerado na autorização e o ARN na compensação.
- **O que fazer:** o simulador gera o Transaction ID na autorização; o merchant grava; a compensação leva Transaction ID e ARN; a liquidação devolve; a conciliação casa por eles (RRN fica como apoio).
- **Critérios de aceite:**
  - [ ] Teste: liquidação com RRN igual e Transaction ID diferente não casa.

### SIM-06 · Chave de zona e troca de chaves por mensagem de rede · P2 · M
- **Problema (matriz 1.7, 1.8, 3.1):** o simulador decripta o PIN com uma chave por cartão e não verifica o PIN; MAC com chave fixa; o `0800` não troca chaves.
- **O que fazer:** ZPK e chave de MAC da zona OrionPay–Visa, trocadas por `0800`; o switch usa a chave da zona; o emissor verifica o PIN (PIN do cartão simulado guardado como PVV ou equivalente).
- **Critérios de aceite:**
  - [ ] Teste: troca de chave por `0800` e venda com PIN certo aprovada / PIN errado `55`, com a chave nova.

### SIM-07 · Stand-in (STIP) e avisos ao emissor · P2 · M
- **Problema (matriz 2.3, 3.2):** emissor fora responde `91`; `0220` é processado como venda nova.
- **O que fazer:** regras de stand-in por emissor (limite por venda e por dia); decisão em stand-in gera aviso ao emissor quando ele volta; `0120`/`0220` tratados como aviso.
- **Critérios de aceite:**
  - [ ] Teste: com o emissor fora, venda dentro do limite de stand-in é aprovada e o emissor recebe o aviso ao voltar; acima do limite, recusada.

### SIM-08 · Ciclo do dia: limite diário, corte e dias úteis · P2 · P
- **Problema (matriz 3.4):** o `daily_spent` dos cartões nunca volta a zero; a liquidação é sempre D+1 corrido.
- **O que fazer:** reinício diário do limite no simulador; calendário de dias úteis para a data de liquidação.
- **Critérios de aceite:**
  - [ ] Teste: gasto do dia volta a zero na virada; venda de sexta liquida no dia útil seguinte.

### SIM-09 · Base II completo: crédito, liquidação líquida e intercâmbio por tabela · P2 · G
- **Problema (matriz 4.1, 4.3, 4.4):** só existe TC 05; liquidação por venda; intercâmbio fixo por produto; o intercâmbio não vai para o razão.
- **O que fazer:** TC 06 (estorno após captura) e TC 07; relatório de liquidação com o líquido do dia; tabela de intercâmbio (produto, MCC, modo de entrada, parcelas); lançamento do recebível da bandeira e do custo de intercâmbio no razão (ADR 0003).
- **Critérios de aceite:**
  - [ ] Teste: venda estornada depois da compensação sai como TC 06 e reduz a liquidação; o líquido do dia bate com a soma das vendas menos intercâmbio.

### SIM-10 · Disputas: chargeback e reapresentação · P2 · G
- **Problema (matriz 4.5):** não existe; tabelas vazias (FIN-18, que este item cobre do lado da rede).
- **O que fazer:** o simulador abre chargeback com motivo e prazo; o interchange recebe, o merchant debita ou bloqueia; reapresentação e resultado.
- **Critérios de aceite:**
  - [ ] Teste: chargeback de venda liquidada debita o lojista (ou a agenda) e registra a disputa; reapresentação aceita devolve.

### SIM-11 · Parcelado lojista com repasse por parcela · P2 · G
- **Problema (matriz 4.6):** a Visa simulada liquida a venda inteira de uma vez (simplificação da ADR 0004).
- **O que fazer:** campos nacionais do parcelamento na autorização; a liquidação repassa cada parcela no vencimento; o portão do settlement passa a ser por parcela.
- **Referência (08/12/2026):** no sistema certificado usado para o layout, cada parcela do parcelado lojista é uma
  apresentação própria (TC 05 no mês da parcela, com o valor da parcela, TCR 2 BRA com *parcela + 10* e `99000` +
  parcelas, ARN por parcela). Hoje a OrionPay apresenta a venda inteira como 1ª parcela (`gateway-visa/tools/base2/LAYOUT.md`).
- **Critérios de aceite:**
  - [ ] Teste: venda em 3x gera três liquidações, uma por vencimento, e cada parcela só é paga depois da sua.

### SIM-12 · Instabilidade realista da rede · P3 · M
- **Problema (matriz 3.3):** `error_probability` é inteiro (0 ou 100%); não há resposta tardia, duplicada nem queda de link.
- **O que fazer:** probabilidade em percentual; resposta depois do timeout do switch; resposta duplicada; derrubar e restabelecer a conexão.
- **Critérios de aceite:**
  - [ ] Teste: com resposta tardia, o switch estorna (`0420`) e a venda não fica aprovada no emissor.

### SIM-14 · Tradução de PIN entre switch e HSM fora do protocolo · P1 · M
- **Problema (matriz 1.7):** no teste com o SoftPOS e cartão físico com senha (06/12/2026), o switch avisa "Frame 'CT' tem 29 bytes, esperado 37" e o HSM de PIN (`hsm_simulator.py`) devolve um PIN traduzido de 16 bytes, quando um PIN block tem 8. O simulador VisaNet "decifra" esse bloco sem erro porque não verifica o PIN (SIM-06): a venda com senha errada passaria. Junto com o eco do DE 52 na resposta (corrigido no gateway-visa #7), esse desencontro fazia a venda com senha voltar 91 depois de aprovada e debitada.
- **O que fazer:** alinhar o comando de tradução (CT/RT) entre switch e HSM: tamanho do frame, PAN de 12 dígitos, chaves de origem (terminal) e destino (zona Visa), PIN block de saída com 8 bytes; teste de contrato dos dois lados. Depois, com o SIM-06, o emissor verifica o PIN.
- **Critérios de aceite:**
  - [ ] Teste: PIN block do terminal traduzido pelo HSM é decifrado pelo simulador com o PIN digitado; frame `CT` no tamanho do protocolo, sem aviso.

### SIM-13 · Roteiro de certificação automatizado · P1 · M
- **O que fazer:** catálogo de casos no formato de homologação de adquirente (venda aprovada com chip e com PIN, recusas por código, estorno total e por timeout, stand-in, duplicidade, compensação com crédito, chargeback, parcelado), rodando no `tools/e2e` contra o simulador. Cada caso cita a linha da matriz; caso de comportamento ainda simplificado fica marcado como pendente, não como aprovado.
- **Critérios de aceite:**
  - [ ] Relatório por caso (aprovado / falhou / pendente de fidelidade), versionado junto da matriz.

### SIM-16 · Lojista conhecido pela Visa: cadastro AMMF (TC 50) e lojista em cada venda · P1 · M
- **Problema (09/12/2026):** a Visa liquida com a adquirente, mas identifica o lojista em cada venda (DE 42/43, TC 05)
  e exige o cadastro dele (AMMF) para intercâmbio, risco e disputas. O simulador não guardava o lojista: as vendas
  `0200` antigas chegaram sem DE 42 e a liquidação só tinha a adquirente.
- **Feito (11/12/2026):** lojista (CNPJ, nome, cidade) em cada liquidação do batch Base II, com resumo e filtro por
  lojista no console; lojista, terminal, MCC e modo de entrada no monitor de tráfego. Cadastro AMMF: o interchange
  manda o TC 50 de cada lojista novo ou alterado (21h ou `POST /jobs/launch/merchant-registration`), a Visa simulada
  confere pelos 21 indicadores e responde ID (código AMMF) ou RJ (motivos), o interchange guarda a situação
  (`visa_interchange.visa_merchant_registration`). A compensação marca a venda de lojista sem cadastro.
  Conferido ao vivo: Atacado Orion cadastrado; os 6 lojistas de teste recusados (CNPJ inválido, sem endereço, sem MCC).
- **Critérios de aceite:**
  - [x] Teste dos dois lados com o mesmo arquivo AMMF (`AmmfLayoutTest` no interchange e no visanet-admin-backend).
  - [x] Venda de lojista sem cadastro aparece no monitor da Visa simulada.
  - [ ] Portal mostra ao lojista a situação do cadastro na bandeira (e o motivo da recusa).
  - [ ] Lojistas de teste com CNPJ válido, endereço e MCC (hoje recusados, de propósito ou não).

### SIM-15 · Especificação oficial do Base II e certificação com a Visa · P0 (antes da rede real) · G
- **Problema:** o layout da compensação e da liquidação está em `gateway-visa/tools/base2/LAYOUT.md`. Em 08/12/2026
  as posições foram conferidas com o código de um sistema de compensação Visa certificado no Brasil (TC 90, TC 05 com
  TCR 0, 1, 2 BRA e 5, TC 91/92, cabeçalho do TC 46, ARN, parcelado nacional) e o interchange e o simulador passaram
  a usá-las. Sobram valores **[confirmar]** (test option e security code do cabeçalho, grupo/subgrupo e serviço do
  VSS-110, portador com senha) e registros **[simulação]** (TC 50 por venda e valores do TC 46 na liquidação; parcelado
  apresentado de uma vez). A especificação oficial (*Base II Clearing Interchange Formats*, relatórios VSS) é
  confidencial e só é entregue a membros credenciados; sem a certificação a Visa não aceita os arquivos da OrionPay.
- **O que fazer:**
  - credenciamento da OrionPay como adquirente na Visa (comercial/regulatório) para receber a especificação;
  - conferir cada campo `[confirmar]` e trocar os registros `[simulação]` pelos oficiais (parcelado nacional, retorno de
    liquidação e conciliação por venda), nos dois lados (interchange e simulador) e na matriz de fidelidade;
  - ARN, BIN da adquirente e Business ID reais (hoje simulados por configuração);
  - TCR 7 (dados do chip: criptograma, ATC, TVR...) nas vendas com chip e aproximação, que o sistema de referência
    manda e a OrionPay ainda não guarda; Transaction Identifier (TID) da autorização no TCR 5 (SIM-05);
  - passar pelos testes de certificação de compensação da Visa (arquivos de teste, rejeições, reapresentação).
- **Critérios de aceite:**
  - [ ] LAYOUT.md sem nenhuma marca `[confirmar]` nem `[simulação]` no que vai para a rede.
  - [ ] Arquivos de teste aceitos no ambiente de certificação da Visa.
  - [ ] Roteiro de certificação (SIM-13) com os casos de compensação e liquidação passando.
- Depende de SEC-11 (número completo da conta) e DB-19 (MCC por lojista).

---

## Ordem sugerida (sprints)

| Sprint | Itens |
|---|---|
| **1: Estancar o risco** | SEC-01, SEC-02, SEC-03, SEC-04, SEC-05, FIN-01, FIN-02, BLD-01, BLD-05 (parcial) |
| **2: Integridade** | SEC-06, SEC-07, FIN-03, FIN-04, FIN-05, MSG-01, MSG-02, BLD-02 |
| **3: Robustez** | FIN-06, FIN-07, SEC-08, ARQ-04, ARQ-05, BLD-03 |
| **Prioridade imediata (banco)** | DB-01, DB-02, depois DB-03, DB-04, DB-05, DB-06 |
| **4: Saúde do código** | ARQ-01, ARQ-02, ARQ-03, ARQ-06, BLD-04 |
| **Saque real (antes de dinheiro de verdade)** | SEC-09 (destino fixo), depois FIN-20 (PIX real) |
| **Simulação fiel da VisaNet** | SIM-13 (roteiro, cresce junto), SIM-14 (PIN), SIM-01 e SIM-02, SIM-03, SIM-04, depois SIM-05 a SIM-12 |
| **Antes da rede real (Visa)** | DB-19 (MCC), SEC-10 e SEC-11 (cartão protegido e PAN para a compensação), depois SIM-15 (Base II oficial e certificação) |
