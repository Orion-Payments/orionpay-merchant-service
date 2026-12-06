# AGENTS.md: OrionPay Merchant Service

Instruções para qualquer agente de IA (Claude, GPT/Codex, Gemini e outros) e para pessoas novas no projeto. É a fonte única: `CLAUDE.md` e `GEMINI.md` só apontam para cá.

Sistema financeiro de adquirência (portal do lojista): autorização, agenda de recebíveis, antecipação, saque. Java 21, Spring Boot 3.5, PostgreSQL, Redis, RabbitMQ, gRPC.

## Antes de mexer no código

Leia a regra que cobre a sua tarefa:

- **Endpoint, caso de uso ou fluxo que move dinheiro** (autorização, saque, antecipação, liquidação, estorno, saldo, razão): [`.claude/skills/orionpay-specialist/SKILL.md`](.claude/skills/orionpay-specialist/SKILL.md).
- **Qualquer teste** (criar, corrigir, provar um bug): [`.claude/skills/orionpay-tester/SKILL.md`](.claude/skills/orionpay-tester/SKILL.md).
- **Decisão de modelo já tomada:** [`docs/adr/`](docs/adr/). A 0001 define que o saldo do lojista é só dinheiro liberado; a 0002, que dinheiro só sai pelo saque e que os saques presos por timeout são do orionpay-merchant-payout; a 0003, que todo journal novo é partida dobrada (contrapartida numa conta da casa); a 0004, que a parcela só é liberada depois que a bandeira liquida a venda e a conciliação casa (RRN + código de autorização).
- **O que falta fazer e o que já foi feito** (IDs `SEC-*`, `FIN-*`, `DB-*`, `ARQ-*`, `BLD-*`, `SIM-*`): [`docs/BACKLOG.md`](docs/BACKLOG.md). Cite o ID em commits e PRs.
- **Banco de dados** (schema, consistência, riscos para produção): [`docs/AVALIACAO_BANCO_DADOS.md`](docs/AVALIACAO_BANCO_DADOS.md).
- **API:** [`docs/ENDPOINTS.md`](docs/ENDPOINTS.md) e `docs/OrionPay_Postman_Collection.json`.
- **Fluxo com a bandeira:** a OrionPay não se conecta à Visa real nesta fase; tudo é testado contra o simulador `gateway-visa`. O que ele reproduz com fidelidade está na matriz `gateway-visa/docs/FIDELIDADE_VISANET.md`; as lacunas são os itens `SIM-*` do backlog. Ao mexer em autorização, estorno, compensação ou liquidação, mude o simulador e a OrionPay juntos e atualize a matriz.

## Build e testes

- **JDK 21 obrigatório.** Com JDK mais novo (ex.: 27) o Lombok quebra no javac com `EndPosTable`; o `maven-enforcer-plugin` barra o build logo no início com uma mensagem clara (BLD-01). Defina `JAVA_HOME` para um JDK 21 antes do Maven.
- Testes: `./mvnw test -Djacoco.skip=true`. O `jacoco-check` exige 90% e quebra o `verify` (BLD-03).
- **Docker ativo**: os testes de repositório e de integração sobem Postgres/Redis/RabbitMQ via Testcontainers. Nunca H2 (queries nativas de Postgres).
- `*IT.java` (contexto completo, mais lentos) roda no `./mvnw verify -Djacoco.skip=true` pelo Failsafe, depois dos testes do Surefire (BLD-02); o `./mvnw test` não roda. Um IT só: `./mvnw verify -Djacoco.skip=true -Dit.test=SettlementResilienceIT -Dtest=NenhumTeste -Dsurefire.failIfNoSpecifiedTests=false`.
- O aviso "Surefire is going to kill self fork JVM" é conhecido (BLD-04) e não indica falha.

## Como entregar uma mudança

1. **Teste vermelho primeiro**: escreva o teste que reproduz o problema e confirme que falha antes de corrigir. Fluxo que move dinheiro ou isola lojista pede teste com Postgres real (Testcontainers), não só mock.
2. Uma **branch por correção**, a partir de `develop` (`fix/<id>-<assunto>`, `docs/<assunto>`).
3. Commits em português, no formato `tipo(escopo): descrição (IDs)`, com o porquê no corpo.
4. **PR para `develop`** com Summary, Evidence (antes/depois) e Merge Danger (one-way/two-way, blast radius), mais um comentário com os pontos para revisão e o que ficou fora.
5. **Merge commit** (`gh pr merge --merge`) e **a branch fica**: o histórico de branches é mantido de propósito.
6. Marque os critérios atendidos no `docs/BACKLOG.md`; registre decisão de modelo como novo ADR em `docs/adr/`.

## Banco de dados

- **Flyway (DB-03):** os quatro schemas deste serviço (`core`, `ops`, `accounting`, `audit`) são controlados pelas migrations em `src/main/resources/db/migration` (histórico em `core.flyway_schema_history`). O Hibernate só valida (`ddl-auto: validate` em todos os profiles). Mudança de schema = **nova** migration `V<n>__descricao.sql` (nunca editar uma já aplicada). Bancos existentes entram sozinhos com `baseline-on-migrate`. `database/` guarda só seeds e scripts de consulta.
- Ordem de deploy pendente:
  1. Este serviço **junto** com o `orionpay.merchant.settlement` e o `orionpay-merchant-payout` (V7, DB-04/ADR 0003: a partir dela todo journal precisa ser balanceado; settlement e payout já gravam a contrapartida nas versões novas). O Flyway aplica V2 a V8 na subida (`reference_key`, `refusal_reason`, estorno do DB-01, `payout_instruction` legada, integridade de `core.transaction`, partidas dobradas e um saque em andamento por lojista, FIN-04). Defina `PIX_ISPB` com o ISPB real: o padrão `00000000` é só para o ambiente local (FIN-09).
  2. `orionpay-merchant-payout` (o `stuckWithdrawalJob` consulta o banco pelo id fim a fim que este serviço grava; ADR 0002).
  3. `orionpay-merchant-reconciliation` **junto ou depois** do payout: ela deixou de resolver saques presos, então antes do payout eles ficariam sem dono.
  4. Ciclo com a bandeira (ADR 0004), **tudo junto**: este serviço (V9, `core.transaction.rrn`), `orionpay-interchange-visa` (V1 a V3: compensação única, conciliação real) e `orionpay.merchant.settlement` (só paga parcela de venda com liquidação `MATCHED`). Sem o interchange processando a liquidação, nenhuma parcela é paga; `SETTLEMENT_REQUIRE_BRAND_SETTLEMENT=false` volta ao pagamento só pela data.
- O switch (`orionpay-switch-adq`) precisa devolver `nsu_acquirer` e `authorization_code` no `AuthorizeResponse` (`src/main/proto/acquirer_switch.proto`) **antes** deste serviço subir: sem eles, toda venda aprovada é recusada aqui (DB-05).
- O banco `orion_payments` é compartilhado: os schemas `switch`, `visa_interchange` e as tabelas `batch_*` são de outros serviços. Este serviço usa `core`, `ops`, `accounting`, `audit`.
- Dados locais são de teste (CNPJs inválidos, transações geradas por `database/insert_test_data.sql`). Correção de saldo é sempre por **lançamento de estorno**, nunca `UPDATE` direto no histórico.

## Ambiente local

- Profile `local` (`application-local.yml`): Postgres `localhost:5432/orion_payments`, usuário `postgres`. Serviço na porta **8085**.
- **Segredos (SEC-07):** nenhum yml versionado tem senha nem JWT secret, e a aplicação não sobe sem eles. Na sua máquina, copie `application-secrets.example.yaml` para `application-secrets.yaml` na raiz do projeto (ignorado pelo git, fora do jar; a aplicação precisa rodar com a raiz como pasta de trabalho, padrão do IntelliJ e do `mvnw spring-boot:run`). Em servidor, use variáveis de ambiente com os mesmos nomes (`JWT_SECRET`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_RABBITMQ_PASS`, `MONITORING_PASSWORD`, `MAIL_PASSWORD`).
- Usuário de teste do portal: `contato@orionpay.com.br` (`ROLE_MERCHANT`). Admin não loga neste serviço (usa o backoffice).
- Os projetos da plataforma ficam em `C:\Users\chico\Github\projects\oriopay-projects`, separados em `backend\` (serviços Java, os projetos C++ e este serviço) e `frontend\` (painéis Next.js e o app Android). No WSL: `/mnt/c/Users/chico/Github/projects/oriopay-projects/...`. Os mais usados com este serviço: `backend\orionpay.merchant.settlement` (liquidação; único que credita parcela paga no saldo) e `frontend\orionpay-merchant-manager` (frontend Next.js, proxy em `src/app/api`).
- **Teste ponta a ponta** (venda real): simulador VisaNet `gateway-visa` (WSL, `cmake-build-wsl/gateway_visa`, porta 8889, banco `visanet-db`) → switch `orionpay-switch-adq` (WSL, `cmake-build-debug-wsl/orionpay_switch_adq`, gRPC 50051, mais `python3 hsm_simulator.py` na 15001) → este serviço (profile `local`, 8085). Os repositórios C++ ficam em `oriopay-projects\backend` (não mais em `CLionProjects`). No profile `local` o gRPC é texto claro; nos demais é TLS (SEC-06): gere os certificados com `tools/gen-dev-certs.sh` do switch, ligue `grpc_tls` no `config.json` dele e passe `SWITCH_GRPC_TRUST_CERT=file:<ca.crt>` e `SWITCH_GRPC_AUTHORITY=orionpay-switch` a este serviço. Cartão de teste: `visa.visanet_simulated_cards` (BIN 435087); terminal: `POS-ORION-992` (`database/dev_seed_terminal_contato.sql`). O switch cria as partições diárias de `switch.transactions` sozinho; o banco do simulador precisa da coluna `pin_block_key` (`gateway-visa/db/01_init_schema.sql`). O aviso de SoftHSM (porta 8000) no simulador só importa para MAC e PIN. O ciclo completo com a bandeira (compensação, liquidação da Visa, conciliação, liberação e saque, com vários lojistas e terminais) roda com `tools/e2e/ciclo_bandeira.py` (ver o `README.md` da pasta); o interchange precisa rodar da raiz do repositório dele (`outbox/`, `data/inbox/`). O `orionpay.merchant.settlement` agora fica em `Orion-Payments/orionpay-merchant-settlement` (o endereço antigo redireciona).
- A porta 8080 local é do **kafka-ui**: frontend sem `NEXT_PUBLIC_API_URL` cai nela e recebe `404 NOT_FOUND`. Cookies de `localhost` são compartilhados entre portas e podem estourar o limite de headers (Next: 431, Tomcat: 400).
