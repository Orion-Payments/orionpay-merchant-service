-- V1: baseline do schema do orionpay-merchant-service (DB-03), gerado em 2026-12-04 com
--     pg_dump -s --no-owner --no-privileges --no-comments das 19 tabelas mapeadas por entidades.
-- Só o que é deste serviço. Ficam de fora (existem no banco compartilhado, mas são de outros serviços ou legado):
--   core.batch_*            Spring Batch do settlement, payout e reconciliation
--   core.shedlock           ShedLock do payout
--   core.backoffice_users   app de backoffice
--   ops.payout_instruction  legado do payout (ADR 0002)
--   core.merchant_document, core.merchant_owner, ops.merchant_price, audit.seed_audit_logs: sem uso neste serviço
-- Bancos existentes entram com baseline-on-migrate (este V1 é marcado como aplicado, sem rodar).

CREATE SCHEMA IF NOT EXISTS core;
CREATE SCHEMA IF NOT EXISTS ops;
CREATE SCHEMA IF NOT EXISTS accounting;
CREATE SCHEMA IF NOT EXISTS audit;

--
--

--
-- Name: journal; Type: TABLE; Schema: accounting; Owner: -
--

CREATE TABLE accounting.journal (
    id uuid NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    description character varying(255) NOT NULL,
    reference_id uuid NOT NULL,
    reference_type character varying(255) NOT NULL
);

--
-- Name: ledger_account; Type: TABLE; Schema: accounting; Owner: -
--

CREATE TABLE accounting.ledger_account (
    id uuid NOT NULL,
    account_code character varying(255) NOT NULL,
    active boolean DEFAULT true NOT NULL,
    balance numeric(19,2) NOT NULL,
    last_update timestamp(6) without time zone,
    account_id uuid NOT NULL,
    merchant_id uuid NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    created_at timestamp(6) without time zone
);

--
-- Name: ledger_entry; Type: TABLE; Schema: accounting; Owner: -
--

CREATE TABLE accounting.ledger_entry (
    id uuid NOT NULL,
    amount numeric(38,2),
    correlation_id uuid,
    created_at timestamp(6) without time zone,
    description character varying(255),
    type character varying(255),
    version bigint,
    journal_id uuid NOT NULL,
    account_id uuid,
    available_at timestamp without time zone NOT NULL,
    reference_key character varying(150)
);

--
-- Name: payout; Type: TABLE; Schema: accounting; Owner: -
--

CREATE TABLE accounting.payout (
    id uuid NOT NULL,
    amount numeric(38,2) NOT NULL,
    completed_at timestamp(6) without time zone,
    created_at timestamp(6) without time zone NOT NULL,
    merchant_id uuid NOT NULL,
    pix_key character varying(255) NOT NULL,
    status character varying(255) NOT NULL,
    updated_at timestamp(6) without time zone,
    external_reference character varying(255),
    CONSTRAINT payout_status_check CHECK (((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('PROCESSING'::character varying)::text, ('SUCCESS'::character varying)::text, ('FAILED'::character varying)::text, ('WAITING_BANK_CONFIRMATION'::character varying)::text, ('COMPLETED'::character varying)::text])))
);

--
-- Name: audit_log; Type: TABLE; Schema: audit; Owner: -
--

CREATE TABLE audit.audit_log (
    "timestamp" timestamp(6) without time zone,
    id uuid NOT NULL,
    action character varying(255),
    details text,
    ip_address character varying(255),
    resource character varying(255),
    user_email character varying(255)
);

--
-- Name: auth_user; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.auth_user (
    id uuid NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    email character varying(255) NOT NULL,
    enabled boolean NOT NULL,
    merchant_id uuid,
    password_hash character varying(255) NOT NULL,
    role character varying(255) NOT NULL,
    updated_at timestamp(6) without time zone,
    CONSTRAINT auth_user_role_check CHECK (((role)::text = ANY (ARRAY[('ROLE_MERCHANT'::character varying)::text, ('ROLE_ADMIN'::character varying)::text])))
);

--
-- Name: chargeback; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.chargeback (
    id uuid NOT NULL,
    amount numeric(38,2),
    created_at timestamp(6) without time zone,
    reason_code character varying(255),
    status character varying(255) NOT NULL,
    transaction_id uuid NOT NULL,
    CONSTRAINT chargeback_status_check CHECK (((status)::text = ANY (ARRAY[('OPEN'::character varying)::text, ('UNDER_REVIEW'::character varying)::text, ('REVERSED'::character varying)::text, ('LOST'::character varying)::text, ('REPRESENTMENT'::character varying)::text])))
);

--
-- Name: merchant; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.merchant (
    id uuid NOT NULL,
    created_at timestamp(6) without time zone,
    document character varying(255) NOT NULL,
    email character varying(255),
    legal_name character varying(255),
    status character varying(255),
    bank_account_id uuid,
    parent_id uuid,
    partner_id uuid,
    CONSTRAINT merchant_status_check CHECK (((status)::text = ANY (ARRAY[('PROVISIONAL'::character varying)::text, ('ACTIVE'::character varying)::text, ('SUSPENDED'::character varying)::text, ('TERMINATED'::character varying)::text, ('AWAITING_ACTIVATION'::character varying)::text])))
);

--
-- Name: merchant_address; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.merchant_address (
    id uuid NOT NULL,
    city character varying(255) NOT NULL,
    complement character varying(255),
    is_main_address boolean,
    neighborhood character varying(255) NOT NULL,
    number character varying(10) NOT NULL,
    state character varying(2) NOT NULL,
    street character varying(255) NOT NULL,
    zip_code character varying(8) NOT NULL,
    merchant_id uuid NOT NULL
);

--
-- Name: outbox; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.outbox (
    id uuid NOT NULL,
    aggregate_id uuid NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    payload text NOT NULL,
    processed_at timestamp(6) without time zone,
    status character varying(255) NOT NULL,
    type character varying(255) NOT NULL,
    CONSTRAINT outbox_status_check CHECK (((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('PROCESSED'::character varying)::text, ('FAILED'::character varying)::text])))
);

--
-- Name: refresh_token; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.refresh_token (
    id uuid NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    expires_at timestamp(6) without time zone NOT NULL,
    revoked boolean NOT NULL,
    token character varying(512) NOT NULL,
    user_id uuid NOT NULL
);

--
-- Name: terminal; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.terminal (
    id uuid NOT NULL,
    created_at timestamp(6) without time zone,
    model character varying(100),
    serial_number character varying(50) NOT NULL,
    status character varying(255) NOT NULL,
    merchant_id uuid NOT NULL,
    CONSTRAINT terminal_status_check CHECK (((status)::text = ANY (ARRAY[('AVAILABLE'::character varying)::text, ('ACTIVE'::character varying)::text, ('INACTIVE'::character varying)::text, ('TERMINATED'::character varying)::text, ('IN_TRANSIT'::character varying)::text])))
);

--
-- Name: transaction; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.transaction (
    id uuid NOT NULL,
    amount numeric(19,2),
    auth_code character varying(20),
    card_bin character varying(6),
    card_brand character varying(20),
    card_holder_name character varying(255),
    card_last_four character varying(4),
    created_at timestamp(6) without time zone,
    currency character varying(3),
    net_amount numeric(19,2),
    nsu character varying(20),
    product_type character varying(255),
    source_entry_mode character varying(20),
    source_ip_address character varying(45),
    source_software_version character varying(20),
    source_terminal_sn character varying(50),
    status character varying(255),
    merchant_id uuid,
    authorization_code character varying(50),
    external_reference character varying(100),
    terminal_id uuid,
    ip_address character varying(255),
    terminal_serial_number character varying(255),
    refusal_reason character varying(255),
    CONSTRAINT transaction_product_type_check CHECK (((product_type)::text = ANY (ARRAY[('DEBIT'::character varying)::text, ('CREDIT_A_VISTA'::character varying)::text, ('CREDIT_PARCELADO'::character varying)::text]))),
    CONSTRAINT transaction_status_check CHECK (((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('APPROVED'::character varying)::text, ('DECLINED'::character varying)::text, ('CANCELLED'::character varying)::text, ('REVERSED'::character varying)::text, ('CHARGED_BACK'::character varying)::text, ('SETTLEMENT_SENT'::character varying)::text])))
);

--
-- Name: transaction_event; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.transaction_event (
    id uuid NOT NULL,
    description character varying(255),
    metadata jsonb,
    occurred_at timestamp(6) without time zone,
    transaction_id uuid,
    type character varying(255),
    CONSTRAINT transaction_event_type_check CHECK (((type)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('APPROVED'::character varying)::text, ('DECLINED'::character varying)::text, ('CANCELLED'::character varying)::text, ('REVERSED'::character varying)::text, ('CHARGED_BACK'::character varying)::text])))
);

--
-- Name: transaction_status_projection; Type: TABLE; Schema: core; Owner: -
--

CREATE TABLE core.transaction_status_projection (
    transaction_id uuid NOT NULL,
    current_status character varying(255),
    is_fully_settled boolean,
    last_update timestamp(6) without time zone,
    CONSTRAINT transaction_status_projection_current_status_check CHECK (((current_status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('APPROVED'::character varying)::text, ('DECLINED'::character varying)::text, ('CANCELLED'::character varying)::text, ('REVERSED'::character varying)::text, ('CHARGED_BACK'::character varying)::text])))
);

--
-- Name: daily_merchant_summary; Type: TABLE; Schema: ops; Owner: -
--

CREATE TABLE ops.daily_merchant_summary (
    id uuid NOT NULL,
    approved_count bigint NOT NULL,
    summary_date date NOT NULL,
    merchant_id uuid NOT NULL,
    total_count bigint NOT NULL,
    total_net_revenue numeric(19,4) NOT NULL,
    total_tpv numeric(19,4) NOT NULL
);

--
-- Name: merchant_bank_account; Type: TABLE; Schema: ops; Owner: -
--

CREATE TABLE ops.merchant_bank_account (
    id uuid NOT NULL,
    account character varying(20) NOT NULL,
    account_digit character varying(2),
    account_type character varying(255) NOT NULL,
    bank_code character varying(3) NOT NULL,
    branch character varying(10) NOT NULL,
    verified boolean NOT NULL,
    merchant_id uuid NOT NULL,
    account_number character varying(30),
    branch_number character varying(20),
    created_at timestamp(6) without time zone,
    is_primary boolean,
    CONSTRAINT merchant_bank_account_account_type_check CHECK (((account_type)::text = ANY (ARRAY[('CHECKING'::character varying)::text, ('SAVINGS'::character varying)::text, ('PAYMENT'::character varying)::text])))
);

--
-- Name: merchant_pricing; Type: TABLE; Schema: ops; Owner: -
--

CREATE TABLE ops.merchant_pricing (
    id uuid NOT NULL,
    brand character varying(255),
    effective_date date,
    mdr_percentage numeric(38,2),
    product_type character varying(255),
    merchant_id uuid,
    anticipation_fee numeric(38,2),
    created_at timestamp(6) without time zone,
    CONSTRAINT merchant_pricing_product_type_check CHECK (((product_type)::text = ANY (ARRAY[('DEBIT'::character varying)::text, ('CREDIT_A_VISTA'::character varying)::text, ('CREDIT_PARCELADO'::character varying)::text])))
);

--
-- Name: settlement_entry; Type: TABLE; Schema: ops; Owner: -
--

CREATE TABLE ops.settlement_entry (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    transaction_id uuid NOT NULL,
    merchant_id uuid NOT NULL,
    terminal_id character varying(255),
    mdr_amount numeric(19,4) NOT NULL,
    net_amount numeric(19,4) NOT NULL,
    expected_settlement_date timestamp(6) without time zone NOT NULL,
    paid_at timestamp without time zone,
    status character varying(255) DEFAULT 'SCHEDULED'::character varying NOT NULL,
    created_at timestamp without time zone DEFAULT now() NOT NULL,
    updated_at timestamp without time zone DEFAULT now() NOT NULL,
    amount numeric(19,4) NOT NULL,
    mdr_rate numeric(5,4),
    processed_at timestamp(6) without time zone,
    mdr_percentage numeric(5,4),
    original_amount numeric(19,4),
    is_anticipated boolean,
    is_blocked boolean,
    installment_number integer,
    total_installments integer,
    retry_count integer DEFAULT 0,
    blocked_reason character varying(255),
    is_collateral boolean,
    prepayment_batch_id uuid,
    interchange_cost numeric(19,4),
    scheme_fee_cost numeric(19,4),
    orion_markup numeric(19,4)
);

--
-- Name: journal journal_pkey; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.journal
    ADD CONSTRAINT journal_pkey PRIMARY KEY (id);

--
-- Name: ledger_account ledger_account_pkey; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_account
    ADD CONSTRAINT ledger_account_pkey PRIMARY KEY (id);

--
-- Name: ledger_entry ledger_entry_pkey; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_entry
    ADD CONSTRAINT ledger_entry_pkey PRIMARY KEY (id);

--
-- Name: payout payout_pkey; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.payout
    ADD CONSTRAINT payout_pkey PRIMARY KEY (id);

--
-- Name: ledger_account uk4iesi8r5qjtidfox3ufe90eol; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_account
    ADD CONSTRAINT uk4iesi8r5qjtidfox3ufe90eol UNIQUE (account_id);

--
-- Name: ledger_account uk8rtucpo4987nextswp2uf57x2; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_account
    ADD CONSTRAINT uk8rtucpo4987nextswp2uf57x2 UNIQUE (merchant_id);

--
-- Name: ledger_account ukh06d528xa0tv9xt30lv6k3eyd; Type: CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_account
    ADD CONSTRAINT ukh06d528xa0tv9xt30lv6k3eyd UNIQUE (account_code);

--
-- Name: audit_log audit_log_pkey; Type: CONSTRAINT; Schema: audit; Owner: -
--

ALTER TABLE ONLY audit.audit_log
    ADD CONSTRAINT audit_log_pkey PRIMARY KEY (id);

--
-- Name: auth_user auth_user_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.auth_user
    ADD CONSTRAINT auth_user_pkey PRIMARY KEY (id);

--
-- Name: chargeback chargeback_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.chargeback
    ADD CONSTRAINT chargeback_pkey PRIMARY KEY (id);

--
-- Name: merchant_address merchant_address_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant_address
    ADD CONSTRAINT merchant_address_pkey PRIMARY KEY (id);

--
-- Name: merchant merchant_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant
    ADD CONSTRAINT merchant_pkey PRIMARY KEY (id);

--
-- Name: outbox outbox_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.outbox
    ADD CONSTRAINT outbox_pkey PRIMARY KEY (id);

--
-- Name: refresh_token refresh_token_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.refresh_token
    ADD CONSTRAINT refresh_token_pkey PRIMARY KEY (id);

--
-- Name: terminal terminal_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.terminal
    ADD CONSTRAINT terminal_pkey PRIMARY KEY (id);

--
-- Name: transaction_event transaction_event_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.transaction_event
    ADD CONSTRAINT transaction_event_pkey PRIMARY KEY (id);

--
-- Name: transaction transaction_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.transaction
    ADD CONSTRAINT transaction_pkey PRIMARY KEY (id);

--
-- Name: transaction_status_projection transaction_status_projection_pkey; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.transaction_status_projection
    ADD CONSTRAINT transaction_status_projection_pkey PRIMARY KEY (transaction_id);

--
-- Name: terminal uk4b9sk2ibyw5upn83yu8mblhbb; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.terminal
    ADD CONSTRAINT uk4b9sk2ibyw5upn83yu8mblhbb UNIQUE (serial_number);

--
-- Name: merchant ukea7monyqr4u7yaasrl058nfsc; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant
    ADD CONSTRAINT ukea7monyqr4u7yaasrl058nfsc UNIQUE (document);

--
-- Name: merchant_address ukk5ryy7v7njye2y3w9dv2f1qut; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant_address
    ADD CONSTRAINT ukk5ryy7v7njye2y3w9dv2f1qut UNIQUE (merchant_id);

--
-- Name: auth_user ukklvc3dss72qnlrjp2bai055mw; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.auth_user
    ADD CONSTRAINT ukklvc3dss72qnlrjp2bai055mw UNIQUE (email);

--
-- Name: refresh_token ukr4k4edos30bx9neoq81mdvwph; Type: CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.refresh_token
    ADD CONSTRAINT ukr4k4edos30bx9neoq81mdvwph UNIQUE (token);

--
-- Name: daily_merchant_summary daily_merchant_summary_pkey; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.daily_merchant_summary
    ADD CONSTRAINT daily_merchant_summary_pkey PRIMARY KEY (id);

--
-- Name: merchant_bank_account merchant_bank_account_pkey; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.merchant_bank_account
    ADD CONSTRAINT merchant_bank_account_pkey PRIMARY KEY (id);

--
-- Name: merchant_pricing merchant_pricing_pkey; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.merchant_pricing
    ADD CONSTRAINT merchant_pricing_pkey PRIMARY KEY (id);

--
-- Name: settlement_entry settlement_entry_pkey; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.settlement_entry
    ADD CONSTRAINT settlement_entry_pkey PRIMARY KEY (id);

--
-- Name: settlement_entry uk_settlement_transaction_installment; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.settlement_entry
    ADD CONSTRAINT uk_settlement_transaction_installment UNIQUE (transaction_id, installment_number);

--
-- Name: merchant_bank_account ukc6j9s96vq2a4jcu2b3adqhuh; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.merchant_bank_account
    ADD CONSTRAINT ukc6j9s96vq2a4jcu2b3adqhuh UNIQUE (merchant_id);

--
-- Name: daily_merchant_summary uksqi3h1jaxhxra9oy8uk3d135k; Type: CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.daily_merchant_summary
    ADD CONSTRAINT uksqi3h1jaxhxra9oy8uk3d135k UNIQUE (merchant_id, summary_date);

--
-- Name: ux_ledger_entry_reference_key; Type: INDEX; Schema: accounting; Owner: -
--

CREATE UNIQUE INDEX ux_ledger_entry_reference_key ON accounting.ledger_entry USING btree (reference_key) WHERE (reference_key IS NOT NULL);

--
-- Name: idx_settlement_expected_date; Type: INDEX; Schema: ops; Owner: -
--

CREATE INDEX idx_settlement_expected_date ON ops.settlement_entry USING btree (expected_settlement_date);

--
-- Name: idx_settlement_merchant_status; Type: INDEX; Schema: ops; Owner: -
--

CREATE INDEX idx_settlement_merchant_status ON ops.settlement_entry USING btree (merchant_id, status);

--
-- Name: idx_settlement_pending_recovery; Type: INDEX; Schema: ops; Owner: -
--

CREATE INDEX idx_settlement_pending_recovery ON ops.settlement_entry USING btree (status, created_at) WHERE ((status)::text = 'PENDING'::text);

--
-- Name: ledger_entry fk832rslhhimdytciwj5fmmbnhh; Type: FK CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_entry
    ADD CONSTRAINT fk832rslhhimdytciwj5fmmbnhh FOREIGN KEY (account_id) REFERENCES accounting.ledger_account(id);

--
-- Name: ledger_entry fkc0ur4kcuw3drackpqr7haq7iy; Type: FK CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_entry
    ADD CONSTRAINT fkc0ur4kcuw3drackpqr7haq7iy FOREIGN KEY (journal_id) REFERENCES accounting.journal(id);

--
-- Name: ledger_account fkivsn8kgufn6mr39b3tkq93bj0; Type: FK CONSTRAINT; Schema: accounting; Owner: -
--

ALTER TABLE ONLY accounting.ledger_account
    ADD CONSTRAINT fkivsn8kgufn6mr39b3tkq93bj0 FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
-- Name: transaction fkcwlugq1eich0rct1w83pewkqc; Type: FK CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.transaction
    ADD CONSTRAINT fkcwlugq1eich0rct1w83pewkqc FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
-- Name: terminal fkfjidqcv1fnoe1fvxnhxvw2oxc; Type: FK CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.terminal
    ADD CONSTRAINT fkfjidqcv1fnoe1fvxnhxvw2oxc FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
-- Name: merchant_address fkhjj4mc5v3oo3v8bkobyccc353; Type: FK CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant_address
    ADD CONSTRAINT fkhjj4mc5v3oo3v8bkobyccc353 FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
-- Name: transaction fkhsb9kiwnb5cluw6dijgxm51mm; Type: FK CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.transaction
    ADD CONSTRAINT fkhsb9kiwnb5cluw6dijgxm51mm FOREIGN KEY (terminal_id) REFERENCES core.terminal(id);

--
-- Name: merchant fkpwiyge5r8x58hscrushpp6qqa; Type: FK CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant
    ADD CONSTRAINT fkpwiyge5r8x58hscrushpp6qqa FOREIGN KEY (bank_account_id) REFERENCES ops.merchant_bank_account(id);

--
-- Name: merchant merchant_parent_id_fkey; Type: FK CONSTRAINT; Schema: core; Owner: -
--

ALTER TABLE ONLY core.merchant
    ADD CONSTRAINT merchant_parent_id_fkey FOREIGN KEY (parent_id) REFERENCES core.merchant(id);

--
-- Name: merchant_pricing fk9ay31si3sulan27xj3q31a07n; Type: FK CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.merchant_pricing
    ADD CONSTRAINT fk9ay31si3sulan27xj3q31a07n FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
-- Name: settlement_entry fk_settlement_merchant; Type: FK CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.settlement_entry
    ADD CONSTRAINT fk_settlement_merchant FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
-- Name: settlement_entry fk_settlement_transaction; Type: FK CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.settlement_entry
    ADD CONSTRAINT fk_settlement_transaction FOREIGN KEY (transaction_id) REFERENCES core.transaction(id);

--
-- Name: merchant_bank_account fksff2ang5y3ii7godqjefo2qch; Type: FK CONSTRAINT; Schema: ops; Owner: -
--

ALTER TABLE ONLY ops.merchant_bank_account
    ADD CONSTRAINT fksff2ang5y3ii7godqjefo2qch FOREIGN KEY (merchant_id) REFERENCES core.merchant(id);

--
--
