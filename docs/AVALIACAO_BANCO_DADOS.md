# Avaliação do banco de dados para produção (2026-12-02)

Base analisada: `orion_payments` local (PostgreSQL), schemas usados por este serviço: `core`, `ops`, `accounting`, `audit`. Análise só de leitura.

**Veredito: não está pronto para produção.** Há dois problemas que já causam perda financeira (saldo creditado em dobro e saque de valor ainda não liquidado) e o schema não é reproduzível (não há migrations).

Os dados atuais são majoritariamente de teste: 1.000 das 1.007 transações vieram de script (`database/insert_test_data.sql`), todos os CNPJs são inválidos e não devem ser migrados.

---

## P0: bloqueiam produção

### DB-01 · Saldo do lojista creditado em dobro
- **Evidência:** o lojista `f18580bb…` tem `balance` = R$ 527,78; as 7 transações dele somam R$ 263,89 líquidos. Os 14 `ledger_entry` são 7 pares para a mesma transação:
  - `"Liquidação Parcela 1 - Transação: …"`, criado na autorização (30/09) por este serviço (`SettlementService.java:199` / `LedgerIntegrationService.java:50`);
  - `"LIQUIDAÇÃO - ID: …"`, criado no pagamento (25/11) pelo `orionpay.merchant.settlement` (`SettlementService.java:38`).
- **Causa:** dois serviços creditam o mesmo saldo pelo mesmo fato, e o banco não impede (sem unicidade por referência).
- **Correção:** definir um único dono do crédito (ADR, ver FIN-07); `UNIQUE (account_id, correlation_id, type)` ou chave de idempotência no `ledger_entry`; corrigir o saldo do lojista afetado com lançamento de estorno auditado (não `UPDATE` direto).

### DB-02 · Saque usa saldo ainda não liquidado
- **Evidência:** `deductBalanceAtomic` debita de `ledger_account.balance` sem considerar `ledger_entry.available_at`. Os créditos de 30/09 tinham `available_at` = 30/10, mas o saldo já estava disponível para saque.
- **Correção:** separar saldo disponível de saldo a receber (ou debitar só até a soma dos lançamentos com `available_at <= now()`).

### DB-03 · Sem migrations versionadas
- **Evidência:** não há Flyway/Liquibase para este serviço (só `visa_interchange.flyway_schema_history`). O profile `local` usa `ddl-auto: update`; as constraints têm nomes gerados pelo Hibernate (`uk4iesi8r…`, `fk832rslh…`); `database/` tem scripts avulsos sem ordem nem controle.
- **Risco:** o schema de produção não é reproduzível nem auditável; `ddl-auto: validate` só detecta divergência, não cria.
- **Correção:** adotar Flyway com um baseline gerado a partir do schema atual revisado; desligar `ddl-auto: update` em todos os profiles.

### DB-04 · A contabilidade não é de partidas dobradas
- **Evidência:** todo `journal` tem 1 único lançamento (só CREDIT); não existe contrapartida. `ledger_entry.amount`, `type` e `account_id` aceitam NULL; `type` é `varchar(255)` sem CHECK; `amount` é `numeric(38,2)` sem restrição de sinal.
- **Correção:** cada journal com ≥ 2 lançamentos e soma de débitos = soma de créditos (validado na aplicação e por job de conciliação); `NOT NULL` + `CHECK (type IN ('DEBIT','CREDIT'))` + `CHECK (amount > 0)`.

### DB-05 · `core.transaction` sem integridade básica
- **Evidência:** `amount`, `net_amount`, `status`, `merchant_id`, `currency`, `product_type`, `card_brand`, `created_at`, `nsu` aceitam NULL. Não há unicidade de NSU/autorização: 7 transações com NSU `00` (o adapter gRPC grava o código de resposta no lugar do NSU, `AcquiringSwitchGrpcAdapter.java:100-109`).
- **Dados hoje:** nenhum nulo e nenhum valor inválido. Mas nada no banco impede.
- **Correção:** `NOT NULL` nas colunas obrigatórias; `CHECK (amount > 0 AND net_amount <= amount)`; corrigir o NSU e criar `UNIQUE (nsu, …)` conforme o contrato com a adquirente.

---

## P1: alto

| ID | Problema | Evidência | Correção |
|---|---|---|---|
| DB-06 | Arredondamento de parcelas perde/cria centavos | 430 de 918 vendas parceladas: soma das parcelas ≠ valor da venda (ex.: R$ 3.068,11 em 8x → R$ 3.068,08). Diferença absoluta acumulada de R$ 16,09 no líquido; até R$ 0,06 por venda. | Alocar o resto na primeira (ou última) parcela; teste de propriedade "soma das parcelas == total". |
| DB-07 | Liquidações vencidas paradas | 2.570 `settlement_entry` com `expected_settlement_date` no passado ainda `PENDING`; `is_anticipated` NULL em todas as 6.631. | Investigar o job de liquidação; `NOT NULL DEFAULT false` nos booleanos; alerta para pendências vencidas. |
| DB-08 | FKs faltando | Sem FK: `accounting.payout.merchant_id`, `core.auth_user.merchant_id`, `core.refresh_token.user_id`, `core.chargeback.transaction_id`, `core.transaction_event.transaction_id`, `core.transaction_status_projection.transaction_id`, `ops.daily_merchant_summary.merchant_id`, `ops.payout_instruction.merchant_id`. Hoje não há órfãos. | Criar as FKs (validar antes com `NOT VALID` + `VALIDATE`). |
| DB-09 | Índices faltando para as consultas reais | Sem índice em `core.transaction (merchant_id, created_at)` (extrato e dashboard), `core.refresh_token (user_id)`, `core.outbox (status)`, `accounting.ledger_entry (account_id)`, `accounting.payout (merchant_id, status)`. | Criar os índices; índice único parcial de saque ativo (FIN-04). Índice duplicado em `core.backoffice_users (email)` pode sair. |
| DB-10 | Tipos monetários inconsistentes | Valores em `numeric(19,2)`, `(19,4)` e `(38,2)`. Taxa em `ops.merchant_pricing.mdr_percentage` é `numeric(38,2)` e em `ops.settlement_entry.mdr_percentage` é `numeric(5,4)`: escalas e semânticas diferentes (percentual × fração). | Padronizar: valores `numeric(19,4)` internamente e `(19,2)` no que é exibido/liquidado; taxas `numeric(7,6)` como fração, documentado. |
| DB-11 | Status sem domínio | Sem CHECK: `ops.settlement_entry.status`, `accounting.ledger_entry.type`, `core.outbox.type`, `ops.payout_instruction.status`. O CHECK de `core.transaction_event.type` não tem `SETTLEMENT_SENT`, que existe em `core.transaction.status`. | CHECKs alinhados aos enums; teste que compara enum Java × CHECK. |
| DB-12 | Lojistas sem cadastro completo | Os 5 lojistas com transações não têm `ledger_account` nem login; o único que opera está `PROVISIONAL`. | Onboarding transacional (lojista + conta contábil + usuário) e bloqueio de transação para status ≠ `ACTIVE`. |

---

## Segurança e conformidade

| ID | Problema | Correção |
|---|---|---|
| DB-13 | `core.refresh_token.token` guarda o JWT completo em claro (444 caracteres). Quem lê o banco sequestra sessões. | Guardar só o hash (SHA-256) e comparar pelo hash. |
| DB-14 | `card_holder_name` gravado em todas as 1.007 transações. O PAN e o CVV **não** são gravados (só BIN + 4 últimos), o que está correto. | Avaliar se o nome é necessário (LGPD: minimização); se for, mascarar ou cifrar. |
| DB-15 | `audit.audit_log` aceita `UPDATE`/`DELETE`/`TRUNCATE` e não tem trigger de proteção. A aplicação local conecta como `postgres` (superusuário). | Usuário de aplicação com privilégio mínimo; `audit_log` só com `INSERT`/`SELECT`; usuário separado por serviço. |
| DB-16 | Banco compartilhado: `switch`, `visa_interchange`, tabelas de batch de outros serviços convivem com as deste serviço, acessíveis pelo mesmo usuário. | Um usuário por serviço, com acesso só aos próprios schemas. |
| DB-17 | `core.backoffice_users.password`: o nome sugere senha em claro (tabela vazia). | Confirmar que guarda hash (BCrypt/Argon2) e renomear para `password_hash`. |
| DB-18 | 33 de 36 colunas de data são `timestamp without time zone`. | Migrar para `timestamptz` (datas de liquidação dependem de fuso e de dia útil). |

---

## O que está correto

- Todas as tabelas têm PK.
- Nenhum PAN ou CVV gravado; cartão só com BIN (6) + últimos 4.
- Unicidades importantes existem: `settlement_entry (transaction_id, installment_number)`, `daily_merchant_summary (merchant_id, summary_date)`, `ledger_account (merchant_id)`, `merchant (document)`, `auth_user (email)`, `terminal (serial_number)`.
- `ledger_account.balance` bate com a soma dos `ledger_entry` (a soma está certa; os lançamentos é que estão duplicados).
- Sem registros órfãos nas colunas sem FK; outbox sem eventos pendentes; refresh tokens expirados estão revogados.

## Ordem sugerida

1. **DB-01 e DB-02** (dinheiro): definir o dono do crédito, bloquear duplicidade no banco, saque só do saldo disponível, corrigir o saldo afetado.
2. **DB-03** (Flyway com baseline revisado). Todas as correções de schema seguintes entram como migrations.
3. **DB-04, DB-05, DB-06** (integridade contábil e de transações).
4. **DB-13 e DB-15** (tokens em hash, usuário de privilégio mínimo, auditoria imutável).
5. Demais itens P1 e conformidade.
