-- V10: Gestão de Aceitação do portal. O lojista liga e desliga os produtos que aceita (débito, crédito à vista,
-- crédito parcelado); com o produto desligado, a autorização recusa a venda antes de chamar o switch.
-- Por produto, e não por bandeira, porque é por produto que a autorização escolhe a taxa (findCurrentPricing).
-- Sem linha = produto aceito: lojistas que já existem continuam vendendo tudo o que vendiam.
CREATE TABLE ops.merchant_acceptance (
    merchant_id  uuid        NOT NULL REFERENCES core.merchant (id),
    product_type varchar(30) NOT NULL,
    accepted     boolean     NOT NULL,
    updated_at   timestamp   NOT NULL DEFAULT now(),
    CONSTRAINT pk_merchant_acceptance PRIMARY KEY (merchant_id, product_type),
    CONSTRAINT ck_merchant_acceptance_product CHECK (product_type IN ('DEBIT', 'CREDIT_A_VISTA', 'CREDIT_PARCELADO'))
);
