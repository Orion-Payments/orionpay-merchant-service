-- V9 (FIN-12, ADR 0004): RRN da bandeira (DE 37) na venda.
-- O switch já devolve o RRN no nsu_brand do AuthorizeResponse; sem a coluna, o valor se perdia e a liquidação
-- da Visa (TC50) não tinha como casar com a venda. A conciliação do interchange busca por RRN + código de
-- autorização, daí o índice. Vendas anteriores ficam com rrn nulo (não há como recuperar sem o switch).
ALTER TABLE core.transaction ADD COLUMN rrn varchar(12);

CREATE INDEX ix_transaction_rrn_auth ON core.transaction (rrn, authorization_code) WHERE rrn IS NOT NULL;
