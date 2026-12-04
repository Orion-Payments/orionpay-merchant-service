-- SOMENTE DESENVOLVIMENTO LOCAL. Não aplicar em homologação nem produção.
-- Cadastra o terminal POS-ORION-992 (usado pelo SoftPOS de teste) para o lojista de teste
-- contato@orionpay.com.br. Desde o SEC-02, a autorização exige terminal ACTIVE do próprio lojista.
-- Idempotente.
INSERT INTO core.terminal (id, created_at, model, serial_number, status, merchant_id)
SELECT gen_random_uuid(), now(), 'SoftPOS', 'POS-ORION-992', 'ACTIVE', u.merchant_id
FROM core.auth_user u
WHERE u.email = 'contato@orionpay.com.br' AND u.merchant_id IS NOT NULL
ON CONFLICT (serial_number) DO NOTHING;
