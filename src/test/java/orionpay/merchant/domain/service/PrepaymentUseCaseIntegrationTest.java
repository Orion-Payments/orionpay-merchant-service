package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.AnticipationRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.LedgerRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.mapper.LedgerMapperImpl;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Antecipação contra Postgres real: trava da parcela (FOR UPDATE) e chave única do razão
 * garantem que a mesma parcela é antecipada e creditada uma única vez.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, PrepaymentUseCase.class, LedgerRepositoryAdapter.class, LedgerMapperImpl.class})
// DB-04: schema real das migrations (Flyway), com as contas da casa e a trigger de journal balanceado
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // cada chamada com a própria transação, como em produção
class PrepaymentUseCaseIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("orionpay_test")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private PrepaymentUseCase prepaymentUseCase;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private LedgerRepositoryAdapter ledgerRepository;

    private UUID merchantId;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        accountId = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO accounting.ledger_account (id, account_id, merchant_id, account_code, balance, active, version) VALUES (?, ?, ?, ?, 0, true, 0)",
                accountId, UUID.randomUUID(), merchantId, "ACC-" + merchantId.toString().substring(0, 8));
        jdbc.update("INSERT INTO ops.merchant_pricing (id, merchant_id, product_type, mdr_percentage, anticipation_fee) VALUES (?, ?, 'CREDIT_A_VISTA', 3.00, 2.50)",
                UUID.randomUUID(), merchantId);
    }

    @Test
    void shouldAnticipateAndCreditOnce_WhenSameInstallmentIsRequestedConcurrently() throws Exception {
        // Given: uma parcela agendada de R$ 1.000,00 para daqui a 30 dias
        UUID installment = scheduledInstallment("1000.00", 30);
        int threads = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        Callable<Boolean> anticipate = () -> {
            start.await();
            try {
                prepaymentUseCase.execute(merchantId, new AnticipationRequest(List.of(installment)));
                return true;
            } catch (Exception e) {
                return false; // "Já antecipado", "Status inválido" ou violação da chave única
            }
        };
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(anticipate));
        }

        // When: 5 pedidos simultâneos da mesma parcela
        start.countDown();
        int succeeded = 0;
        for (Future<Boolean> r : results) {
            if (r.get(60, TimeUnit.SECONDS)) succeeded++;
        }
        pool.shutdown();

        // Then: uma antecipação só, um crédito só (R$ 1.000,00 - R$ 25,00 de custo)
        assertThat(succeeded).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountId))
                .isEqualByComparingTo("975.00");
        // Filtra pela conta deste teste: outros testes da classe também antecipam no mesmo banco.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE type = 'PREPAYMENT_CREDIT' AND account_id = ?", Integer.class, accountId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reference_key FROM accounting.ledger_entry WHERE type = 'PREPAYMENT_CREDIT' AND account_id = ?", String.class, accountId))
                .isEqualTo("PREPAYMENT_CREDIT:" + installment);
        assertThat(jdbc.queryForObject("SELECT status FROM ops.settlement_entry WHERE id = ?", String.class, installment))
                .isEqualTo("ANTICIPATED");
    }

    /**
     * FIN-08: o crédito da antecipação já entra líquido da taxa; PREPAYMENT_FEE é só o registro da taxa retida.
     * As somas do razão (dashboard e checagem de saldo do estorno) descontavam a taxa de novo.
     * Visto no teste ponta a ponta de 04/12: conta R$ 287,41 x dashboard R$ 286,81 (taxa de R$ 0,60 duas vezes).
     */
    @Test
    void shouldReportSameAvailableBalanceEverywhere_AfterAnticipation() {
        // Given: parcela de R$ 1.000,00 antecipada (custo R$ 25,00, crédito líquido R$ 975,00)
        UUID installment = scheduledInstallment("1000.00", 30);
        prepaymentUseCase.execute(merchantId, new AnticipationRequest(List.of(installment)));

        // Then: conta, soma do razão (estorno) e dashboard mostram o mesmo saldo disponível
        assertThat(jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountId))
                .isEqualByComparingTo("975.00");
        assertThat(ledgerRepository.findRealAvailableBalance(merchantId)).isEqualByComparingTo("975.00");
        // FIN-11: o mesmo caminho do dashboard, com o horário da aplicação (o relógio do Postgres do Docker anda ~1 s atrás)
        assertThat(ledgerRepository.getLedgerBalances(merchantId).getAvailableBalance()).isEqualByComparingTo("975.00");
    }

    @Test
    void shouldRejectAnticipation_WhenInstallmentWasAlreadyPaid() {
        // Given: parcela já liquidada pelo settlement-service (dinheiro já está no saldo)
        UUID installment = scheduledInstallment("500.00", 10);
        jdbc.update("UPDATE ops.settlement_entry SET status = 'PAID' WHERE id = ?", installment);

        // When
        boolean anticipated;
        try {
            prepaymentUseCase.execute(merchantId, new AnticipationRequest(List.of(installment)));
            anticipated = true;
        } catch (Exception e) {
            anticipated = false;
        }

        // Then: não credita de novo
        assertThat(anticipated).isFalse();
        assertThat(jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountId))
                .isEqualByComparingTo("0.00");
    }

    private UUID scheduledInstallment(String net, int daysAhead) {
        UUID id = UUID.randomUUID();
        // Schema real: a parcela tem FK para a venda (fk_settlement_transaction)
        UUID transactionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO core.transaction (id, merchant_id, amount, net_amount, product_type, status, created_at)
                VALUES (?, ?, ?, ?, 'CREDIT_A_VISTA', 'APPROVED', now())""",
                transactionId, merchantId, new BigDecimal(net), new BigDecimal(net));
        jdbc.update("""
                INSERT INTO ops.settlement_entry (id, transaction_id, merchant_id, installment_number, total_installments,
                    amount, mdr_amount, net_amount, expected_settlement_date, status, is_anticipated, is_blocked,
                    created_at, updated_at, processed_at)
                VALUES (?, ?, ?, 1, 1, ?, 0, ?, ?, 'SCHEDULED', false, false, now(), now(), now())""",
                id, transactionId, merchantId, new BigDecimal(net), new BigDecimal(net),
                Timestamp.valueOf(LocalDate.now().plusDays(daysAhead).atStartOfDay()));
        return id;
    }
}
