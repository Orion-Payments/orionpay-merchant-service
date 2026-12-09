"""Teste ponta a ponta do estorno (FIN-17 / SIM-02). SÓ AMBIENTE LOCAL DE DESENVOLVIMENTO.

Faz uma venda de verdade (merchant-service -> switch -> simulador VisaNet), estorna pelo endpoint do portal e confere
cada camada: a venda REVERSED, as parcelas canceladas, o 0400 no switch, a venda marcada como estornada no emissor e o
saldo do cartão devolvido uma vez só. Depois confere as proteções: estorno repetido e venda já compensada.

Pré-requisitos: gateway-visa, switch, HSM e merchant-service no ar (sem o interchange e o settlement).
Uso:
    PGPASSWORD=... E2E_EMAIL=... E2E_PASSWORD=... python -I tools/e2e/estorno.py [--terminal POS-ATACADO-01]
Variáveis: PGHOST (localhost), PGUSER (postgres), PGPASSWORD, E2E_EMAIL e E2E_PASSWORD (lojista dono do terminal),
MERCHANT_URL (http://localhost:8085).
"""
from __future__ import annotations

import argparse
import os
import sys
import time
import uuid
from decimal import Decimal
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from ciclo_bandeira import MERCHANT_URL, http, luhn, mask, one, psql  # noqa: E402

CARTAO_PREFIXO = "435087990000099"  # faixa própria do teste no simulador (BIN 435087, emissor ORION_ISS)


def check(ok: bool, texto: str, falhas: list[str]) -> None:
    print(("  ok   " if ok else "  FALHOU ") + texto)
    if not ok:
        falhas.append(texto)


def preparar_cartao() -> str:
    pan = luhn(CARTAO_PREFIXO)
    psql("visanet-db", f"""
        INSERT INTO visa.visanet_simulated_cards (card_number_masked, pan, bin_prefix, balance, is_active, issuer_id,
            daily_limit, daily_spent)
        VALUES ('{mask(pan)}', '{pan}', '435087', 10000.00, true, 'ORION_ISS', 0, 0)
        ON CONFLICT (pan) DO UPDATE SET balance = 10000.00, daily_spent = 0, is_active = true, force_response_code = NULL""")
    return pan


def saldo_cartao(pan: str) -> Decimal:
    return Decimal(one("visanet-db", f"SELECT balance FROM visa.visanet_simulated_cards WHERE pan = '{pan}'"))


def vender(token: str, terminal: str, pan: str, valor: str) -> str:
    st, resp = http("POST", f"{MERCHANT_URL}/api/v1/transactions/authorize", {
        "amount": valor, "productType": "CREDIT_A_VISTA", "installments": 1, "terminalSn": terminal,
        "externalReference": f"E2E-ESTORNO-{uuid.uuid4().hex[:6]}", "entryMode": "MANUAL", "cardBrand": "VISA",
        "cardHolderName": "CLIENTE ESTORNO", "cardNumber": pan, "expirationDate": "12/30", "cvv": "123",
    }, token=token, headers={"X-Idempotency-Key": str(uuid.uuid4())})
    if st != 200:
        raise RuntimeError(f"venda não aprovada ({st}): {resp}")
    return resp["id"]


def estornar(token: str, venda: str) -> tuple[int, dict]:
    return http("POST", f"{MERCHANT_URL}/api/v1/transactions/refund",
                {"transactionId": venda, "reason": "Teste ponta a ponta do estorno"}, token=token)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--terminal", default="POS-ATACADO-01")
    ap.add_argument("--valor", default="37.90")
    args = ap.parse_args()

    st, login = http("POST", f"{MERCHANT_URL}/api/auth/login",
                     {"email": os.environ["E2E_EMAIL"], "password": os.environ["E2E_PASSWORD"]})
    if st != 200:
        print("login falhou:", st, login)
        return 1
    token = login["accessToken"]
    falhas: list[str] = []

    print("1. Venda real")
    pan = preparar_cartao()
    antes = saldo_cartao(pan)
    venda = vender(token, args.terminal, pan, args.valor)
    nsu, status = psql("orion_payments", f"SELECT nsu, status FROM core.transaction WHERE id = '{venda}'")[0]
    print(f"  venda {venda} NSU {nsu} {status}")
    check(saldo_cartao(pan) == antes - Decimal(args.valor), "cartão debitado no emissor", falhas)
    time.sleep(2)  # parcelas são criadas pelo listener do evento de venda
    parcelas = one("orion_payments", f"SELECT count(*) FROM ops.settlement_entry WHERE transaction_id = '{venda}'")
    print(f"  {parcelas} parcela(s) na agenda")

    print("2. Estorno pelo endpoint do portal")
    st, resp = estornar(token, venda)
    print(f"  {st} {resp}")
    check(st == 200 and resp.get("status") == "REVERSED", "estorno aprovado", falhas)
    check(one("orion_payments", f"SELECT status FROM core.transaction WHERE id = '{venda}'") == "REVERSED",
          "venda REVERSED no merchant-service", falhas)
    abertas = one("orion_payments", f"SELECT count(*) FROM ops.settlement_entry WHERE transaction_id = '{venda}' AND status <> 'CANCELLED'")
    check(abertas == "0", "parcelas canceladas na agenda", falhas)
    check(saldo_cartao(pan) == antes, "valor devolvido ao cartão no emissor", falhas)
    estornada = psql("visanet-db", f"""
        SELECT reversed_at IS NOT NULL, reversal_stan FROM visa.visanet_network_log
        WHERE mti IN ('0100', '0200') AND stan = '{nsu}' AND response_code = '00' ORDER BY id DESC LIMIT 1""")
    check(bool(estornada) and estornada[0][0] == "t", "venda marcada como estornada no emissor", falhas)
    check(one("orion_payments", f"SELECT count(*) FROM switch.transactions WHERE mti = '0400' AND nsu_adquirer = '{resp.get('networkNsu')}'") == "1",
          "0400 registrado no switch", falhas)

    print("3. Estorno repetido")
    st, resp = estornar(token, venda)
    print(f"  {st} {resp}")
    check(st == 400 and "já foi estornada" in str(resp), "segundo estorno recusado", falhas)
    check(saldo_cartao(pan) == antes, "cartão não recebe duas vezes", falhas)

    print("4. Venda já compensada")
    compensada = one("orion_payments", f"""
        SELECT t.id FROM core.transaction t JOIN visa_interchange.visa_clearing_sent c ON c.transaction_id = t.id
        WHERE t.status = 'APPROVED' AND t.merchant_id = '{login['merchantId']}' LIMIT 1""")
    if compensada:
        st, resp = estornar(token, compensada)
        print(f"  {st} {resp}")
        check(st == 400 and "compensação" in str(resp), "venda compensada recusada com motivo claro", falhas)
        check(one("orion_payments", f"SELECT status FROM core.transaction WHERE id = '{compensada}'") == "APPROVED",
              "venda compensada continua APPROVED", falhas)
    else:
        print("  (sem venda compensada deste lojista: pulado)")

    print()
    print("RESULTADO:", "tudo certo" if not falhas else f"{len(falhas)} falha(s)")
    return 0 if not falhas else 1


if __name__ == "__main__":
    sys.exit(main())
