"""Teste ponta a ponta do ciclo com a bandeira (FIN-19, ADR 0004). SÓ AMBIENTE LOCAL DE DESENVOLVIMENTO.

Vende por vários lojistas e terminais, gera a compensação, simula a Visa devolvendo a liquidação (com divergências
injetadas), espera a conciliação, avança a data das parcelas, espera o settlement pagar, faz um saque e confere cada
venda em todas as camadas. Termina com código 1 se alguma conferência falhar.

Pré-requisitos (ver README.md desta pasta): serviços no ar (gateway-visa, switch, HSM, merchant-service, settlement,
interchange), RabbitMQ e Redis, cadastro do lojista de teste (contato@orionpay.com.br).

Uso:
    PGPASSWORD=... E2E_PASSWORD=... python -I tools/e2e/ciclo_bandeira.py [--lojistas 3] [--terminais 2] [--vendas 4]

Variáveis: PGHOST (localhost), PGUSER (postgres), PGPASSWORD (obrigatória), E2E_PASSWORD (senha do lojista de teste,
obrigatória: os usuários do teste recebem a mesma), MERCHANT_URL (http://localhost:8085),
INTERCHANGE_URL (http://localhost:8097), INTERCHANGE_DIR e GATEWAY_VISA_DIR (pastas irmãs deste repositório).
"""
from __future__ import annotations

import argparse
import json
import os
import random
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from dataclasses import dataclass, field
from decimal import Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
BACKEND = REPO.parent
MERCHANT_URL = os.environ.get("MERCHANT_URL", "http://localhost:8085")
INTERCHANGE_URL = os.environ.get("INTERCHANGE_URL", "http://localhost:8097")
INTERCHANGE_DIR = Path(os.environ.get("INTERCHANGE_DIR", BACKEND / "orionpay-interchange-visa"))
GATEWAY_VISA_DIR = Path(os.environ.get("GATEWAY_VISA_DIR", BACKEND / "gateway-visa"))
CONTATO = "contato@orionpay.com.br"

# Perfis de cartão no simulador (visanet-db). Faixa própria do teste: 43508799000000xx.
PERFIS = {
    "normal": dict(balance=1_000_000, daily_limit=0, force=None, peso=80, qtd=6),
    "saldo_baixo": dict(balance=5, daily_limit=0, force=None, peso=8, qtd=1),
    "nao_honrar": dict(balance=1_000_000, daily_limit=0, force="05", peso=7, qtd=1),
    "fraude": dict(balance=1_000_000, daily_limit=0, force="59", peso=5, qtd=1),
}


# ---------------------------------------------------------------- infraestrutura

def psql(db: str, sql: str) -> list[list[str]]:
    env = dict(os.environ, PGHOST=os.environ.get("PGHOST", "localhost"), PGUSER=os.environ.get("PGUSER", "postgres"))
    r = subprocess.run(["psql", "-d", db, "-v", "ON_ERROR_STOP=1", "-At", "-F", "\t", "-c", sql],
                       capture_output=True, text=True, env=env, encoding="utf-8")
    if r.returncode != 0:
        raise RuntimeError(f"psql falhou: {r.stderr.strip()}\nSQL: {sql[:300]}")
    return [l.split("\t") for l in r.stdout.splitlines() if l]


def one(db: str, sql: str) -> str:
    rows = psql(db, sql)
    return rows[0][0] if rows else ""


def http(method: str, url: str, body=None, token=None, headers=None, timeout=60):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    h.update(headers or {})
    req = urllib.request.Request(url, data=json.dumps(body).encode() if body is not None else None,
                                 headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            return resp.status, json.loads(raw) if raw else None
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, raw.decode(errors="replace")[:300]


def luhn(prefixo: str) -> str:
    """Completa o PAN com o dígito verificador (o merchant valida com @CreditCardNumber)."""
    soma = 0
    for i, d in enumerate(reversed(prefixo)):
        n = int(d)
        if i % 2 == 0:
            n *= 2
            n -= 9 if n > 9 else 0
        soma += n
    return prefixo + str((10 - soma % 10) % 10)


def mask(pan: str) -> str:
    return pan[:6] + "******" + pan[-4:]


def etapa(titulo: str) -> None:
    print(f"\n=== {titulo}", flush=True)


# ---------------------------------------------------------------- 1. preparação

@dataclass
class Lojista:
    merchant_id: str
    nome: str
    email: str
    terminais: list[str]
    token: str = ""


def preparar(n_lojistas: int, n_terminais: int) -> tuple[list[Lojista], dict[str, list[str]]]:
    etapa(f"1. Preparação: {n_lojistas} lojistas x {n_terminais} terminais, cartões por perfil")
    if not one("orion_payments", "SELECT count(*) FROM information_schema.columns "
                                 "WHERE table_schema='core' AND table_name='transaction' AND column_name='rrn'") == "1":
        raise SystemExit("core.transaction.rrn não existe: suba o merchant-service (Flyway V9) antes.")

    contato = psql("orion_payments", f"SELECT merchant_id FROM core.auth_user WHERE email = '{CONTATO}'")
    if not contato:
        raise SystemExit(f"Usuário {CONTATO} não encontrado: restaure o cadastro de teste.")
    ids = [contato[0][0]] + [r[0] for r in psql("orion_payments", f"""
        SELECT id FROM core.merchant WHERE status = 'ACTIVE' AND id <> '{contato[0][0]}'
        ORDER BY legal_name LIMIT {max(0, n_lojistas - 1)}""")]

    lojistas = []
    for i, mid in enumerate(ids):
        email = CONTATO if i == 0 else f"e2e-lojista-{mid[:8]}@orionpay.test"
        # Usuário de teste com a mesma senha do lojista de teste (hash copiado, nada de senha no código).
        psql("orion_payments", f"""
            INSERT INTO core.auth_user (id, created_at, email, enabled, merchant_id, password_hash, role, updated_at)
            SELECT gen_random_uuid(), now(), '{email}', true, '{mid}', password_hash, 'ROLE_MERCHANT', now()
              FROM core.auth_user WHERE email = '{CONTATO}'
               AND NOT EXISTS (SELECT 1 FROM core.auth_user WHERE email = '{email}')""")
        # Conta do lojista no razão (recebe a parcela paga) e taxa de débito, que os lojistas antigos não têm.
        psql("orion_payments", f"""
            INSERT INTO accounting.ledger_account (id, account_code, active, balance, account_id, merchant_id, version, created_at, kind)
            SELECT gen_random_uuid(), 'CC-' || upper(left(replace('{mid}', '-', ''), 8)), true, 0, gen_random_uuid(),
                   '{mid}', 0, now(), 'MERCHANT'
             WHERE NOT EXISTS (SELECT 1 FROM accounting.ledger_account WHERE merchant_id = '{mid}')""")
        psql("orion_payments", f"""
            INSERT INTO ops.merchant_pricing (id, merchant_id, product_type, mdr_percentage, anticipation_fee, effective_date)
            SELECT gen_random_uuid(), merchant_id, 'DEBIT', 1.50, anticipation_fee, effective_date
              FROM ops.merchant_pricing
             WHERE merchant_id = '{mid}' AND product_type = 'CREDIT_A_VISTA'
               AND NOT EXISTS (SELECT 1 FROM ops.merchant_pricing WHERE merchant_id = '{mid}' AND product_type = 'DEBIT')
             LIMIT 1""")
        for t in range(1, n_terminais + 1):
            psql("orion_payments", f"""
                INSERT INTO core.terminal (id, created_at, model, serial_number, status, merchant_id)
                VALUES (gen_random_uuid(), now(), 'E2E', 'E2E-{mid[:8]}-{t}', 'ACTIVE', '{mid}')
                ON CONFLICT (serial_number) DO NOTHING""")
        terminais = [r[0] for r in psql("orion_payments", f"""
            SELECT serial_number FROM core.terminal WHERE merchant_id = '{mid}' AND status = 'ACTIVE'
             ORDER BY (serial_number LIKE 'E2E-%') DESC, serial_number LIMIT {n_terminais}""")]
        nome = one("orion_payments", f"SELECT legal_name FROM core.merchant WHERE id = '{mid}'")
        lojistas.append(Lojista(mid, nome, email, terminais))
        print(f"  {nome:32} {email:42} terminais: {', '.join(terminais)}")

    cartoes: dict[str, list[str]] = {}
    seq = 0
    for perfil, p in PERFIS.items():
        for _ in range(p["qtd"]):
            seq += 1
            pan = luhn(f"435087990000{seq:03d}")
            force = f"'{p['force']}'" if p["force"] else "NULL"
            psql("visanet-db", f"""
                INSERT INTO visa.visanet_simulated_cards (card_number_masked, pan, bin_prefix, issuer_id, balance, daily_limit,
                                                          daily_spent, is_active, force_response_code)
                VALUES ('{mask(pan)}', '{pan}', '435087', 'ORION_ISS', {p['balance']}, {p['daily_limit']}, 0, true, {force})
                ON CONFLICT (pan) DO UPDATE SET balance = EXCLUDED.balance, daily_limit = EXCLUDED.daily_limit,
                    daily_spent = 0, is_active = true, force_response_code = EXCLUDED.force_response_code""")
            cartoes.setdefault(perfil, []).append(pan)
    print("  cartões: " + ", ".join(f"{k}={len(v)}" for k, v in cartoes.items()))
    return lojistas, cartoes


# ---------------------------------------------------------------- 2. vendas

@dataclass
class Venda:
    lojista: Lojista
    terminal: str
    perfil: str
    valor: Decimal
    produto: str
    parcelas: int
    http_status: int = 0
    transaction_id: str = ""
    resposta: str = ""
    extra: dict = field(default_factory=dict)


def vender(lojistas: list[Lojista], cartoes: dict[str, list[str]], por_terminal: int, seed: int) -> list[Venda]:
    etapa(f"2. Vendas: {por_terminal} por terminal")
    rnd = random.Random(seed)
    senha = os.environ["E2E_PASSWORD"]
    perfis = list(PERFIS)
    pesos = [PERFIS[p]["peso"] for p in perfis]
    vendas = []
    for loj in lojistas:
        st, login = http("POST", f"{MERCHANT_URL}/api/auth/login", {"email": loj.email, "password": senha})
        if st != 200:
            raise SystemExit(f"login de {loj.email} falhou: {st} {login}")
        loj.token = login.get("accessToken") or login.get("token")
        for terminal in loj.terminais:
            for _ in range(por_terminal):
                perfil = rnd.choices(perfis, pesos)[0]
                produto = rnd.choice(["CREDIT_A_VISTA", "CREDIT_A_VISTA", "CREDIT_PARCELADO", "DEBIT"])
                parcelas = rnd.choice([2, 3, 6]) if produto == "CREDIT_PARCELADO" else 1
                valor = Decimal(rnd.randint(1000, 40000)) / 100
                v = Venda(loj, terminal, perfil, valor, produto, parcelas)
                pan = rnd.choice(cartoes[perfil])
                st, resp = http("POST", f"{MERCHANT_URL}/api/v1/transactions/authorize", {
                    "amount": str(valor), "productType": produto, "installments": parcelas, "terminalSn": terminal,
                    "externalReference": f"E2E-{uuid.uuid4().hex[:8]}", "entryMode": "MANUAL", "cardBrand": "VISA",
                    "cardHolderName": "CLIENTE E2E", "cardNumber": pan, "expirationDate": "12/30", "cvv": "123",
                }, token=loj.token, headers={"X-Idempotency-Key": str(uuid.uuid4())})
                v.http_status = st
                if isinstance(resp, dict):
                    v.transaction_id = str(resp.get("id") or "")
                    v.resposta = str(resp.get("status") or resp.get("code") or resp.get("message") or "")
                vendas.append(v)
    aprov = sum(1 for v in vendas if v.http_status == 200)
    print(f"  {len(vendas)} vendas: {aprov} aprovadas, {len(vendas) - aprov} negadas")
    return vendas


# ---------------------------------------------------------------- 3 a 5. compensação, Visa, conciliação

def compensar() -> Path:
    etapa("3. Compensação (interchange)")
    st, r = http("POST", f"{INTERCHANGE_URL}/jobs/launch/outgoing-clearing", timeout=300)
    print(f"  {st} {r}")
    if st != 200 or r.get("status") != "COMPLETED" or not r.get("file"):
        raise SystemExit("compensação não gerou arquivo")
    arquivo = Path(r["file"])
    return arquivo if arquivo.is_absolute() else INTERCHANGE_DIR / arquivo


def liquidar_visa(compensacao: Path, divergencias: list[str]) -> Path:
    etapa(f"4. Visa devolve a liquidação (divergências: {' '.join(divergencias) or 'nenhuma'})")
    entrada = INTERCHANGE_DIR / "data" / "inbox"
    # --dias-liquidacao 1: a Visa simulada segue o prazo real (crédito em 27 dias); o roteiro não pode esperar,
    # então pede tudo num arquivo só, liquidado amanhã.
    r = subprocess.run([sys.executable, "-I", str(GATEWAY_VISA_DIR / "tools" / "base2" / "liquidacao.py"),
                        str(compensacao), str(entrada), "--dias-liquidacao", "1", *divergencias],
                       capture_output=True, text=True)
    print("  " + (r.stdout.strip() or r.stderr.strip()))
    if r.returncode != 0:
        raise SystemExit("simulador de liquidação falhou")
    return Path(r.stdout.split("gravada: ")[1].split(" (")[0])


def aguardar_conciliacao(liquidacao: Path, timeout=120) -> str:
    etapa("5. Conciliação (interchange lê a pasta de entrada)")
    nome = liquidacao.name
    fim = time.time() + timeout
    while time.time() < fim:
        status = one("orion_payments", f"SELECT status_name FROM visa_interchange.visa_file_control "
                                       f"WHERE file_name = '{nome}' ORDER BY id DESC LIMIT 1")
        if status and status != "PROCESSING":
            print(f"  arquivo {nome}: {status}")
            return status
        time.sleep(2)
    raise SystemExit(f"liquidação {nome} não foi processada em {timeout}s")


# ---------------------------------------------------------------- 6 a 8. liberação e saque

def avancar_tempo(ids: list[str]) -> int:
    etapa("6. Avança o tempo: a 1ª parcela das vendas do teste vence agora (simulação de data)")
    lista = ",".join(f"'{i}'" for i in ids)
    n = one("orion_payments", f"""
        WITH u AS (UPDATE ops.settlement_entry SET expected_settlement_date = now() - interval '1 minute'
                    WHERE transaction_id IN ({lista}) AND installment_number = 1 AND status = 'SCHEDULED' RETURNING 1)
        SELECT count(*) FROM u""")
    print(f"  {n} parcelas vencidas")
    return int(n)


def aguardar_pagamento(ids_esperados: list[str], timeout=180) -> None:
    etapa("7. Settlement paga as parcelas vencidas de vendas conciliadas (job a cada minuto)")
    lista = ",".join(f"'{i}'" for i in ids_esperados) or "NULL"
    fim = time.time() + timeout
    while time.time() < fim:
        pagas = int(one("orion_payments", f"SELECT count(*) FROM ops.settlement_entry WHERE transaction_id IN ({lista}) "
                                          f"AND installment_number = 1 AND status = 'PAID'"))
        print(f"  {pagas}/{len(ids_esperados)} parcelas pagas", flush=True)
        if pagas >= len(ids_esperados):
            time.sleep(65)  # mais um ciclo do job: confirma que as divergentes continuam paradas
            return
        time.sleep(15)
    print("  tempo esgotado esperando o settlement")


def sacar(loj: Lojista) -> dict:
    etapa(f"8. Saque PIX de {loj.nome}")
    saldo = Decimal(one("orion_payments", f"SELECT balance FROM accounting.ledger_account WHERE merchant_id = '{loj.merchant_id}'") or "0")
    valor = min(saldo, Decimal("10.00"))
    if valor <= 0:
        print("  sem saldo liberado; saque não feito")
        return {"feito": False, "saldo_antes": saldo, "merchant_id": loj.merchant_id}
    st, r = http("POST", f"{MERCHANT_URL}/api/v1/merchants/withdrawals", {"amount": str(valor), "pixKey": loj.email},
                 token=loj.token, headers={"X-Idempotency-Key": str(uuid.uuid4())})
    depois = Decimal(one("orion_payments", f"SELECT balance FROM accounting.ledger_account WHERE merchant_id = '{loj.merchant_id}'"))
    print(f"  {st} {r} | saldo {saldo} -> {depois}")
    return {"feito": True, "status": st, "valor": valor, "saldo_antes": saldo, "saldo_depois": depois,
            "merchant_id": loj.merchant_id}


# ---------------------------------------------------------------- 9. conferência

def conferir(vendas: list[Venda], liquidacao: Path, divergencias: dict, saque: dict) -> bool:
    etapa("9. Conferência por camada")
    aprovadas = [v for v in vendas if v.http_status == 200 and v.transaction_id]
    negadas = [v for v in vendas if v.http_status != 200]
    ids = [v.transaction_id for v in aprovadas]
    lista = ",".join(f"'{i}'" for i in ids) or "NULL"
    camadas = {r[0]: r for r in psql("orion_payments", f"""
        SELECT t.id, t.status, coalesce(t.rrn, ''),
               (SELECT count(*) FROM switch.transactions s WHERE s.nsu_adquirer = t.nsu AND s.response_code = '00'
                                                            AND s.created_at::date = t.created_at::date),
               coalesce((SELECT c.file_name FROM visa_interchange.visa_clearing_sent c WHERE c.transaction_id = t.id), ''),
               coalesce((SELECT string_agg(m.reconciliation_status, '+' ORDER BY m.id)
                           FROM visa_interchange.visa_settlement_master m
                          WHERE m.rrn_number = t.rrn AND m.auth_code = coalesce(t.authorization_code, t.auth_code)), ''),
               coalesce((SELECT se.status FROM ops.settlement_entry se WHERE se.transaction_id = t.id AND se.installment_number = 1), ''),
               coalesce((SELECT se.net_amount::text FROM ops.settlement_entry se WHERE se.transaction_id = t.id AND se.installment_number = 1), ''),
               (SELECT count(*) FROM accounting.ledger_entry e JOIN ops.settlement_entry se ON e.reference_key = 'CREDIT:' || se.id
                 WHERE se.transaction_id = t.id)
          FROM core.transaction t WHERE t.id IN ({lista})""")}

    print(f"\n  {'venda':10} {'lojista':24} {'perfil':11} {'produto':16} {'valor':>8} | merchant switch compensação "
          f"liquidação   parcela1  crédito")
    for v in vendas:
        if v.http_status != 200:
            print(f"  {'(negada)':10} {v.lojista.nome[:24]:24} {v.perfil:11} {v.produto:16} {v.valor:>8} | "
                  f"HTTP {v.http_status} {v.resposta[:40]}")
            continue
        c = camadas.get(v.transaction_id)
        if not c:
            print(f"  {v.transaction_id[:8]:10} venda não encontrada no banco")
            continue
        _, st, rrn, sw, arq, conc, parc, liq, cred = c
        v.extra = dict(status=st, rrn=rrn, switch=int(sw), compensacao=bool(arq), conciliacao=conc, parcela=parc,
                       liquido=liq, credito=int(cred))
        print(f"  {v.transaction_id[:8]:10} {v.lojista.nome[:24]:24} {v.perfil:11} {v.produto:16} {v.valor:>8} | "
              f"{st:8} {'ok' if int(sw) else '--':6} {'ok' if arq else '--':11} {conc or '--':12} {parc:9} {cred}")

    falhas = []

    def check(cond: bool, texto: str):
        print(f"  [{'OK ' if cond else 'FALHOU'}] {texto}")
        if not cond:
            falhas.append(texto)

    print()
    ex = [v.extra for v in aprovadas]
    check(all(e.get("rrn") for e in ex), f"todas as {len(ex)} aprovadas têm RRN (FIN-12)")
    check(all(e.get("switch") == 1 for e in ex), "todas as aprovadas estão no switch")
    check(all(e.get("compensacao") for e in ex), "todas as aprovadas foram para a compensação (FIN-14)")
    negadas_ids = [v.transaction_id for v in negadas if v.transaction_id]
    if negadas_ids:
        n_comp = one("orion_payments", "SELECT count(*) FROM visa_interchange.visa_clearing_sent WHERE transaction_id IN ("
                     + ",".join(f"'{i}'" for i in negadas_ids) + ")")
        check(n_comp == "0", "nenhuma negada na compensação")

    omitidas, alteradas, desconhecidas = divergencias["omitir"], divergencias["alterar_valor"], divergencias["desconhecidas"]
    matched = [e for e in ex if e.get("conciliacao") == "MATCHED"]
    disputed = [e for e in ex if e.get("conciliacao") == "DISPUTED"]
    sem_liq = [e for e in ex if e.get("conciliacao") == ""]
    check(len(sem_liq) == omitidas, f"{omitidas} venda(s) sem liquidação da Visa (omitidas pelo simulador)")
    check(len(disputed) == alteradas, f"{alteradas} venda(s) DISPUTED (valor alterado pela Visa)")
    check(len(matched) == len(ex) - omitidas - alteradas, f"{len(ex) - omitidas - alteradas} vendas MATCHED (FIN-15)")
    n_unmatched = int(one("orion_payments", f"""
        SELECT count(*) FROM visa_interchange.visa_settlement_master m JOIN visa_interchange.visa_file_control f
            ON f.id = m.file_control_id WHERE f.file_name = '{liquidacao.name}' AND m.reconciliation_status = 'UNMATCHED_VISA'"""))
    check(n_unmatched == desconhecidas, f"{desconhecidas} liquidação(ões) UNMATCHED_VISA (RRN desconhecido)")

    check(all(e.get("parcela") == "PAID" for e in matched), "1ª parcela PAGA em todas as MATCHED (FIN-13)")
    check(all(e.get("parcela") == "SCHEDULED" for e in disputed + sem_liq),
          "1ª parcela PARADA (SCHEDULED) nas divergentes e nas sem liquidação: dinheiro não liberado")
    check(all(e.get("credito") == (1 if e.get("parcela") == "PAID" else 0) for e in ex),
          "um crédito no razão por parcela paga, nenhum nas paradas")

    desbal = one("orion_payments", """
        SELECT count(*) FROM (SELECT j.id FROM accounting.journal j JOIN accounting.ledger_entry e ON e.journal_id = j.id
                               WHERE NOT coalesce(j.legacy, false)
                               GROUP BY j.id HAVING sum(CASE WHEN e.side = 'D' THEN e.amount ELSE 0 END)
                                                <> sum(CASE WHEN e.side = 'C' THEN e.amount ELSE 0 END)) x""")
    check(desbal == "0", "todos os journals balanceados (ADR 0003)")

    for loj in {v.lojista.merchant_id: v.lojista for v in aprovadas}.values():
        creditado = sum(Decimal(e["liquido"]) for v, e in ((v, v.extra) for v in aprovadas)
                        if v.lojista.merchant_id == loj.merchant_id and e.get("parcela") == "PAID")
        saldo = Decimal(one("orion_payments", f"SELECT balance FROM accounting.ledger_account WHERE merchant_id = '{loj.merchant_id}'") or "0")
        sacado = saque["valor"] if saque.get("feito") and loj.merchant_id == saque["merchant_id"] else Decimal(0)
        check(saldo == creditado - sacado, f"saldo de {loj.nome[:28]} = parcelas pagas - saque ({saldo} = {creditado} - {sacado})")

    if saque.get("feito"):
        check(saque["status"] == 200 and saque["saldo_depois"] == saque["saldo_antes"] - saque["valor"],
              f"saque PIX de {saque['valor']} concluído e debitado")

    print(f"\n  Resultado: {len(falhas)} falha(s)")
    return not falhas


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--lojistas", type=int, default=3)
    ap.add_argument("--terminais", type=int, default=2)
    ap.add_argument("--vendas", type=int, default=4, help="vendas por terminal")
    ap.add_argument("--seed", type=int, default=20261205)
    ap.add_argument("--omitir", type=int, default=1)
    ap.add_argument("--alterar-valor", type=int, default=1)
    ap.add_argument("--desconhecidas", type=int, default=1)
    a = ap.parse_args()
    for var in ("PGPASSWORD", "E2E_PASSWORD"):
        if not os.environ.get(var):
            raise SystemExit(f"defina {var}")

    lojistas, cartoes = preparar(a.lojistas, a.terminais)
    vendas = vender(lojistas, cartoes, a.vendas, a.seed)
    aprovadas = [v.transaction_id for v in vendas if v.http_status == 200 and v.transaction_id]
    if len(aprovadas) <= a.omitir + a.alterar_valor:
        raise SystemExit("poucas vendas aprovadas para as divergências pedidas")
    compensacao = compensar()
    div = {"omitir": a.omitir, "alterar_valor": a.alterar_valor, "desconhecidas": a.desconhecidas}
    liquidacao = liquidar_visa(compensacao, [f"--omitir={a.omitir}", f"--alterar-valor={a.alterar_valor}",
                                             f"--desconhecidas={a.desconhecidas}"])
    aguardar_conciliacao(liquidacao)
    avancar_tempo(aprovadas)
    casadas = [r[0] for r in psql("orion_payments", "SELECT transaction_id_orionpay FROM visa_interchange.visa_settlement_master "
                                                    "WHERE reconciliation_status = 'MATCHED' AND transaction_id_orionpay IN ("
                                                    + ",".join(f"'{i}'" for i in aprovadas) + ")")]
    aguardar_pagamento(casadas)
    saque = sacar(lojistas[0])
    return 0 if conferir(vendas, liquidacao, div, saque) else 1


if __name__ == "__main__":
    sys.exit(main())
