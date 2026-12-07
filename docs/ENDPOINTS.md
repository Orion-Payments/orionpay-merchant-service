# Endpoints — OrionPay Merchant Service

O serviço tem 24 endpoints REST em 10 controllers. Os controllers ficam em
`src/main/java/orionpay/merchant/infrastructure/adapters/input/rest/controller/`.

## Auth: `/api/auth` (`AuthController`)

| Método | Path |
|---|---|
| POST | `/api/auth/login` |
| POST | `/api/auth/refresh` |
| POST | `/api/auth/register` |
| GET | `/api/auth/me` |

## Merchants: `/api/v1/merchants`

| Método | Path | Controller |
|---|---|---|
| POST | `/api/v1/merchants/onboarding` | `MerchantController` |
| GET | `/api/v1/merchants/{id}/anticipation/available` | `AnticipationController` |
| GET | `/api/v1/merchants/{id}/anticipation/pricing` | `AnticipationController` |
| POST | `/api/v1/merchants/{id}/anticipation/execute` | `AnticipationController` |
| GET | `/api/v1/merchants/{id}/agenda` | `FinancialAgendaController` |
| GET | `/api/v1/merchants/agenda/{settlementId}/detail` | `FinancialAgendaController` |
| POST | `/api/v1/merchants/withdrawals` | `WithdrawController` |
| GET | `/api/v1/merchants/withdrawals/history` | `WithdrawController` |

## Transações: `/api/v1/transactions`

| Método | Path | Controller |
|---|---|---|
| POST | `/api/v1/transactions/authorize` | `TransactionController` |
| GET | `/api/v1/transactions/extrato` | `TransactionController` |
| POST | `/api/v1/transactions/refund` | `TransactionController` |
| POST | `/api/v1/transactions/{transactionId}/send-email` | `TransactionEmailController` |

## Terminais: `/api/v1/terminals` (`TerminalController`)

| Método | Path | Observação |
|---|---|---|
| GET | `/api/v1/terminals` | Terminais do lojista do token (`id`, `serialNumber`, `model`, `status`, `statusDescription`). Qualquer `merchantId` enviado é ignorado. |

## Dashboard: `/api/v1/dashboard` (`DashboardController`)

| Método | Path |
|---|---|
| GET | `/api/v1/dashboard/{merchantId}/summary` |

## Liquidações: `/api/v1/settlements` (`SettlementController`)

| Método | Path |
|---|---|
| GET | `/api/v1/settlements/schedule` |
| GET | `/api/v1/settlements/schedule/{settlementDate}` |

## Observações

- O serviço não expõe nenhum endpoint gRPC. O único `.proto`
  (`src/main/proto/acquirer_switch.proto`, com o método `AuthorizeTransaction`)
  define uma chamada que sai do serviço para o acquirer switch.
- Só lojistas usam este serviço: toda rota autenticada exige `ROLE_MERCHANT`, e o `/api/auth/login` recusa admin com o mesmo 401 de senha errada. O admin usa o app de backoffice.
- Esta lista não inclui endpoints do Actuator ou do Swagger, se estiverem habilitados.
