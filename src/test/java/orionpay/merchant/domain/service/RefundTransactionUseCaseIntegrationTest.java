package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.TransactionNotFoundException;
import orionpay.merchant.domain.model.Refund;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.LedgerRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.MerchantRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.RefundAgendaRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.TransactionRepositoryAdapter;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FIN-17: estorno de venda até a rede. Antes o caso de uso validava e lançava "não implementado"; o portador nunca
 * recebia o dinheiro de volta. Banco real com as migrations (a trigger da V7 confere a partida dobrada no COMMIT) e a
 * rede simulada por mock da porta do switch.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, RefundTransactionUseCase.class, RefundLedgerService.class, RefundAgendaRepository.class,
        LedgerRepositoryAdapter.class, TransactionRepositoryAdapter.class, MerchantRepositoryAdapter.class,
        RefundTransactionUseCaseIntegrationTest.Mappers.class})
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // o caso de uso abre a própria transação, como em produção
class RefundTransactionUseCaseIntegrationTest {

    @Configuration
    @ComponentScan("orionpay.merchant.infrastructure.adapters.output.persistence.mapper")
    static class Mappers {}

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("orionpay_test").withUsername("test").withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private RefundTransactionUseCase refundUseCase;
    @Autowired private RefundLedgerService refundLedgerService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager txManager;
    @MockitoBean private AcquiringSwitchPort acquiringSwitch;

    private UUID merchantId;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        merchantId = newMerchant();
        accountId = jdbc.queryForObject("SELECT id FROM accounting.ledger_account WHERE merchant_id = ?", UUID.class, merchantId);
    }

    // ---------------------------------------------------------------- venda ainda não paga: cancela a agenda

    @Test
    void unpaidSale_isReversedOnTheNetwork_andItsInstallmentsAreCancelled() {
        UUID sale = approvedSale(merchantId, "300.00", "004060", "120716004060", "504026");
        installment(sale, 1, "145.50", "SCHEDULED");
        installment(sale, 2, "145.50", "SCHEDULED");
        networkAnswers("00");

        RefundResponse res = refundUseCase.execute(merchantId, new RefundRequest(sale, "Compra não reconhecida"));

        assertThat(res.status()).isEqualTo("REVERSED");
        assertThat(res.cancelledFromAgenda()).isEqualByComparingTo("291.00");
        assertThat(res.debitedFromBalance()).isEqualByComparingTo("0");
        assertThat(statusOf(sale)).isEqualTo("REVERSED");
        assertThat(jdbc.queryForList("SELECT status FROM ops.settlement_entry WHERE transaction_id = ?", String.class, sale))
                .containsOnly("CANCELLED");
        assertThat(balance()).isEqualByComparingTo("0");

        // A rede recebe os dados da venda original (sem PAN): NSU, RRN, autorização, terminal e valor
        var sent = org.mockito.ArgumentCaptor.forClass(Refund.Request.class);
        verify(acquiringSwitch).refundTransaction(sent.capture());
        assertThat(sent.getValue().getOriginalNsu()).isEqualTo("004060");
        assertThat(sent.getValue().getOriginalRrn()).isEqualTo("120716004060");
        assertThat(sent.getValue().getOriginalAuthorizationCode()).isEqualTo("504026");
        assertThat(sent.getValue().getTerminalSerialNumber()).isEqualTo("POS-TESTE-01");
        assertThat(sent.getValue().getAmount()).isEqualByComparingTo("300.00");
    }

    // ---------------------------------------------------------------- parte já paga: volta do saldo, em partida dobrada

    @Test
    void partlyPaidSale_debitsOnlyWhatWasPaid_withDoubleEntry() {
        UUID sale = approvedSale(merchantId, "200.00", "004061", "120716004061", "504027");
        UUID paid = installment(sale, 1, "97.00", "PAID");
        installment(sale, 2, "97.00", "SCHEDULED");
        creditPaidInstallment(paid, "97.00");
        networkAnswers("00");

        RefundResponse res = refundUseCase.execute(merchantId, new RefundRequest(sale, "Devolução do produto"));

        assertThat(res.cancelledFromAgenda()).isEqualByComparingTo("97.00");
        assertThat(res.debitedFromBalance()).isEqualByComparingTo("97.00");
        assertThat(balance()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT status FROM ops.settlement_entry WHERE id = ?", String.class, paid))
                .isEqualTo("PAID"); // o que foi pago fica pago; quem devolve é o saldo
        // Débito no lojista e crédito na conta da casa de estornos, no mesmo journal (a trigger da V7 aceitou o COMMIT)
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM accounting.ledger_entry e JOIN accounting.ledger_account a ON a.id = e.account_id
                WHERE e.correlation_id = ? AND e.type = 'REFUND_DEBIT'
                  AND ((a.merchant_id = ? AND e.side = 'D') OR (a.account_code = 'HOUSE_REFUND' AND e.side = 'C'))
                """, Integer.class, sale, merchantId)).isEqualTo(2);
    }

    @Test
    void refundIsRejectedBeforeTheNetwork_whenWhatWasPaidIsNoLongerInTheBalance() {
        UUID sale = approvedSale(merchantId, "200.00", "004062", "120716004062", "504028");
        UUID paid = installment(sale, 1, "97.00", "PAID");
        creditPaidInstallment(paid, "97.00");
        withdraw("87.00"); // o lojista já sacou quase tudo: sobram R$ 10,00

        DomainException ex = assertThrows(DomainException.class,
                () -> refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")));

        assertThat(ex.getCode()).isEqualTo("INSUFFICIENT_BALANCE_FOR_REFUND");
        verify(acquiringSwitch, never()).refundTransaction(any());
        assertThat(statusOf(sale)).isEqualTo("APPROVED");
    }

    // ---------------------------------------------------------------- nada muda quando a rede não aprova

    @Test
    void networkRefusal_changesNothing() {
        UUID sale = approvedSale(merchantId, "50.00", "004063", null, "504029");
        installment(sale, 1, "48.50", "SCHEDULED");
        networkAnswers("25");

        DomainException ex = assertThrows(DomainException.class,
                () -> refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")));

        assertThat(ex.getMessage()).contains("não encontrou a venda original");
        assertThat(statusOf(sale)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT status FROM ops.settlement_entry WHERE transaction_id = ?", String.class, sale))
                .isEqualTo("SCHEDULED");
    }

    @Test
    void noAnswerFromTheNetwork_changesNothing_andCanBeRetried() {
        UUID sale = approvedSale(merchantId, "50.00", "004064", null, "504030");
        when(acquiringSwitch.refundTransaction(any())).thenReturn(Optional.empty());

        DomainException ex = assertThrows(DomainException.class,
                () -> refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")));

        assertThat(ex.getCode()).isEqualTo("REFUND_NOT_CONFIRMED");
        assertThat(statusOf(sale)).isEqualTo("APPROVED");

        networkAnswers("00"); // nova tentativa
        assertThat(refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")).status()).isEqualTo("REVERSED");
    }

    // ---------------------------------------------------------------- proteções

    @Test
    void saleOfAnotherMerchant_looksLikeItDoesNotExist() {
        UUID other = newMerchant();
        UUID sale = approvedSale(other, "80.00", "004065", null, "504031");

        assertThrows(TransactionNotFoundException.class,
                () -> refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")));
        verify(acquiringSwitch, never()).refundTransaction(any());
    }

    @Test
    void saleAlreadySentToClearing_isNotReversedByA0400() {
        UUID sale = approvedSale(merchantId, "80.00", "004066", "120716004066", "504032");
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS visa_interchange");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS visa_interchange.visa_clearing_sent (
                    transaction_id uuid PRIMARY KEY, file_name varchar(120) NOT NULL, rrn varchar(12) NOT NULL,
                    auth_code varchar(6) NOT NULL, amount numeric(19,2) NOT NULL, sent_at timestamp NOT NULL DEFAULT now())""");
        jdbc.update("INSERT INTO visa_interchange.visa_clearing_sent (transaction_id, file_name, rrn, auth_code, amount) VALUES (?, 'CMP_TESTE', '120716004066', '504032', 80.00)", sale);

        DomainException ex = assertThrows(DomainException.class,
                () -> refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")));

        assertThat(ex.getCode()).isEqualTo("REFUND_AFTER_CLEARING");
        verify(acquiringSwitch, never()).refundTransaction(any());
    }

    @Test
    void reversedSale_cannotBeRefundedAgain_andTheLedgerIsWrittenOnce() {
        UUID sale = approvedSale(merchantId, "200.00", "004067", "120716004067", "504033");
        UUID paid = installment(sale, 1, "194.00", "PAID");
        creditPaidInstallment(paid, "194.00");
        networkAnswers("00");
        refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste"));

        DomainException again = assertThrows(DomainException.class,
                () -> refundUseCase.execute(merchantId, new RefundRequest(sale, "Teste")));
        assertThat(again.getCode()).isEqualTo("ALREADY_REVERSED");

        // Mesmo se a gravação for chamada de novo (dois pedidos que passaram juntos pela rede), não debita duas vezes
        assertThat(refundLedgerService.apply(merchantId, sale, "004067", "Teste").alreadyReversed()).isTrue();
        assertThat(balance()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE correlation_id = ? AND type = 'REFUND_DEBIT' AND account_id = ?",
                Integer.class, sale, accountId)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- apoio

    private void networkAnswers(String code) {
        when(acquiringSwitch.refundTransaction(any())).thenReturn(Optional.of(Refund.Result.builder()
                .responseCode(code).description("rede").nsuAcquirer("004999").refundId(UUID.randomUUID().toString()).build()));
    }

    private UUID newMerchant() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                id, String.format("%014d", ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO accounting.ledger_account (id, account_id, merchant_id, account_code, balance, active, version) VALUES (?, ?, ?, ?, 0, true, 0)",
                UUID.randomUUID(), UUID.randomUUID(), id, "ACC-" + id.toString().substring(0, 8));
        return id;
    }

    private UUID approvedSale(UUID merchant, String amount, String nsu, String rrn, String authCode) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO core.transaction (id, merchant_id, amount, net_amount, product_type, status, created_at,
                    nsu, auth_code, authorization_code, rrn, source_terminal_sn, terminal_serial_number, card_brand, currency)
                VALUES (?, ?, ?, ?, 'CREDIT_A_VISTA', 'APPROVED', now(), ?, ?, ?, ?, 'POS-TESTE-01', 'POS-TESTE-01', 'VISA', 'BRL')""",
                id, merchant, new BigDecimal(amount), new BigDecimal(amount).multiply(new BigDecimal("0.97")), nsu, authCode, authCode, rrn);
        return id;
    }

    private UUID installment(UUID sale, int number, String net, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO ops.settlement_entry (id, transaction_id, merchant_id, installment_number, total_installments,
                    amount, mdr_amount, net_amount, expected_settlement_date, status, is_anticipated, is_blocked,
                    created_at, updated_at, processed_at)
                VALUES (?, ?, ?, ?, 2, ?, 0, ?, now() + interval '30 days', ?, false, false, now(), now(), now())""",
                id, sale, merchantId, number, new BigDecimal(net), new BigDecimal(net), status);
        return id;
    }

    /** Crédito de parcela paga, como o orionpay.merchant.settlement grava (lojista C + HOUSE_SETTLEMENT D). */
    private void creditPaidInstallment(UUID installmentId, String net) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            UUID journal = UUID.randomUUID();
            jdbc.update("INSERT INTO accounting.journal (id, created_at, description, reference_id, reference_type) VALUES (?, now(), 'liquidação', ?, 'SETTLEMENT')",
                    journal, installmentId);
            jdbc.update("""
                    INSERT INTO accounting.ledger_entry (id, amount, correlation_id, created_at, description, type, version, journal_id, account_id, available_at, reference_key, side)
                    VALUES (?, ?, ?, now(), 'liquidação', 'CREDIT', 0, ?, ?, now(), ?, 'C')""",
                    UUID.randomUUID(), new BigDecimal(net), installmentId, journal, accountId, "CREDIT:" + installmentId);
            UUID house = jdbc.queryForObject("SELECT id FROM accounting.ledger_account WHERE account_code = 'HOUSE_SETTLEMENT'", UUID.class);
            jdbc.update("""
                    INSERT INTO accounting.ledger_entry (id, amount, correlation_id, created_at, description, type, version, journal_id, account_id, available_at, reference_key, side)
                    VALUES (?, ?, ?, now(), 'liquidação', 'CREDIT', 0, ?, ?, now(), ?, 'D')""",
                    UUID.randomUUID(), new BigDecimal(net), installmentId, journal, house, "CREDIT:" + installmentId + ":HOUSE_SETTLEMENT");
            jdbc.update("UPDATE accounting.ledger_account SET balance = balance + ? WHERE id = ?", new BigDecimal(net), accountId);
        });
    }

    /** Saque concluído, como o merchant-service grava (lojista D + HOUSE_PAYOUT C). */
    private void withdraw(String amount) {
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            UUID payout = UUID.randomUUID();
            UUID journal = UUID.randomUUID();
            jdbc.update("INSERT INTO accounting.journal (id, created_at, description, reference_id, reference_type) VALUES (?, now(), 'saque', ?, 'PAYOUT')",
                    journal, payout);
            jdbc.update("""
                    INSERT INTO accounting.ledger_entry (id, amount, correlation_id, created_at, description, type, version, journal_id, account_id, available_at, reference_key, side)
                    VALUES (?, ?, ?, now(), 'saque', 'WITHDRAWAL_COMPLETED', 0, ?, ?, now(), ?, 'D')""",
                    UUID.randomUUID(), new BigDecimal(amount), payout, journal, accountId, "WITHDRAWAL_COMPLETED:" + payout);
            UUID house = jdbc.queryForObject("SELECT id FROM accounting.ledger_account WHERE account_code = 'HOUSE_PAYOUT'", UUID.class);
            jdbc.update("""
                    INSERT INTO accounting.ledger_entry (id, amount, correlation_id, created_at, description, type, version, journal_id, account_id, available_at, reference_key, side)
                    VALUES (?, ?, ?, now(), 'saque', 'WITHDRAWAL_COMPLETED', 0, ?, ?, now(), ?, 'C')""",
                    UUID.randomUUID(), new BigDecimal(amount), payout, journal, house, "WITHDRAWAL_COMPLETED:" + payout + ":HOUSE_PAYOUT");
            jdbc.update("UPDATE accounting.ledger_account SET balance = balance - ? WHERE id = ?", new BigDecimal(amount), accountId);
        });
    }

    private String statusOf(UUID sale) {
        return jdbc.queryForObject("SELECT status FROM core.transaction WHERE id = ?", String.class, sale);
    }

    private BigDecimal balance() {
        return jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountId);
    }
}
