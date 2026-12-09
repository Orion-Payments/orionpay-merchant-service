-- DB-19: MCC (Merchant Category Code) do lojista. Vai na autorização (DE 18) e na compensação (TC 05, posições
-- 133-136); define o segmento do intercâmbio na bandeira. Nulo só para lojista antigo: a autorização e a compensação
-- usam o MCC padrão da configuração enquanto o cadastro não for completado.
ALTER TABLE core.merchant
    ADD COLUMN IF NOT EXISTS mcc varchar(4);

ALTER TABLE core.merchant
    ADD CONSTRAINT ck_merchant_mcc_formato CHECK (mcc IS NULL OR mcc ~ '^[0-9]{4}$');

COMMENT ON COLUMN core.merchant.mcc IS 'Merchant Category Code (4 dígitos), DB-19';
