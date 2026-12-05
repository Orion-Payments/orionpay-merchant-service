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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.application.ports.output.PaymentServicePort;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.domain.model.PixEndToEndIdGenerator;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.WithdrawRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.LedgerRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PayoutEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPayoutRepository;

import java.math.BigDecimal;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * Saque contra Postgres real.
 * FIN-01: reserva (débito + saque + lançamento) é tudo-ou-nada.
 * FIN-02: estorno de saque é atômico no saldo e acontece uma única vez por saque.
 * FIN-04: no máximo um saque em andamento por lojista, garantido pelo banco.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, WithdrawMoneyUseCase.class, LedgerRepositoryAdapter.class, PixEndToEndIdGenerator.class,
        WithdrawMoneyUseCaseIntegrationTest.Beans.class})
// DB-04: schema real das migrations (Flyway), com as contas da casa e a trigger de journal balanceado
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // o caso de uso controla as próprias transações, como em produção
class WithdrawMoneyUseCaseIntegrationTest {

    /** Mappers e serviços de domínio do saque (o @DataJpaTest só sobe repositórios). */
    @Configuration
    @ComponentScan(basePackages = {
            "orionpay.merchant.infrastructure.adapters.output.persistence.mapper",
            "orionpay.merchant.domain.service.withdraw"})
    static class Beans {}

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private WithdrawMoneyUseCase useCase;
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private JpaPayoutRepository payoutRepository;
    @MockitoBean private PaymentServicePort paymentService;
    @MockitoBean private IdempotencyService idempotencyService;

    private UUID merchantId;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        accountId = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO accounting.ledger_account (id, account_id, merchant_id, account_code, balance, active, version) VALUES (?, ?, ?, ?, 1000.00, true, 0)",
                accountId, UUID.randomUUID(), merchantId, "ACC-" + merchantId.toString().substring(0, 8));
    }

    @Test
    void happyPath_debitsOnce_completesPayout_andRecordsEndToEndId() {
        org.mockito.Mockito.when(paymentService.processPixPayout(any(), any(), any())).thenReturn(true);

        useCase.execute(merchantId, new WithdrawRequest(new BigDecimal("300.00"), "chave@pix"), "idem-ok");

        assertThat(balance()).isEqualByComparingTo("700.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE type = 'DEBIT' AND account_id = ?", Integer.class, accountId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM accounting.payout WHERE merchant_id = ?", String.class, merchantId))
                .isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT external_reference FROM accounting.payout WHERE merchant_id = ?", String.class, merchantId))
                .as("FIN-09: id fim a fim do PIX gravado").hasSize(32).startsWith("E");
    }

    /** SEC-01: o saque usa só o lojista do token; o saldo de outro lojista nunca muda. */
    @Test
    void sec01_withdrawalByMerchantA_neverTouchesMerchantB() {
        UUID merchantB = UUID.randomUUID();
        UUID accountB = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista B', 'b@t.com', 'ACTIVE', now())",
                merchantB, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO accounting.ledger_account (id, account_id, merchant_id, account_code, balance, active, version) VALUES (?, ?, ?, ?, 5000.00, true, 0)",
                accountB, UUID.randomUUID(), merchantB, "ACC-" + merchantB.toString().substring(0, 8));
        org.mockito.Mockito.when(paymentService.processPixPayout(any(), any(), any())).thenReturn(true);

        // When: o lojista A (do token) saca
        useCase.execute(merchantId, new WithdrawRequest(new BigDecimal("300.00"), "chave@pix"), "idem-sec01");

        // Then: só A foi debitado; B intacto, sem saque nem lançamento
        assertThat(balance()).isEqualByComparingTo("700.00");
        assertThat(jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountB))
                .isEqualByComparingTo("5000.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.payout WHERE merchant_id = ?", Integer.class, merchantB)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE account_id = ?", Integer.class, accountB)).isZero();
    }

    @Test
    void fin01_whenPayoutSaveFails_balanceIsUntouchedAndNoOrphanEntry() {
        doThrow(new RuntimeException("falha simulada ao gravar o saque")).when(payoutRepository).save(any(PayoutEntity.class));

        assertThatThrownBy(() -> useCase.execute(merchantId, new WithdrawRequest(new BigDecimal("300.00"), "chave@pix"), "idem-fin01"))
                .isInstanceOf(RuntimeException.class);

        assertThat(balance()).as("o débito não pode ficar sem o saque").isEqualByComparingTo("1000.00");
        assertThat(entries()).as("nenhum ledger_entry órfão").isZero();
    }

    @Test
    void fin02_parallelReversalsForDifferentPayouts_endWithCorrectBalance() throws Exception {
        // Given: 5 saques de R$ 100 já reservados (saldo 1000 -> 500) e recusados pelo banco.
        // Desde o FIN-04 só um saque fica PENDING por lojista; os outros usam o status legado PROCESSING
        // (fora do índice) para testar estornos simultâneos na mesma conta.
        int n = 5;
        List<PayoutEntity> payouts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            payouts.add(reservedPayout("100.00", i == 0 ? "PENDING" : "PROCESSING"));
        }
        jdbc.update("UPDATE accounting.ledger_account SET balance = balance - 500.00 WHERE id = ?", accountId);

        // When: os 5 estornos ao mesmo tempo
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> results = new ArrayList<>();
        for (PayoutEntity p : payouts) {
            Callable<Void> reversal = () -> {
                start.await();
                useCase.failPayout(p, "idem-" + p.getId(), "banco recusou");
                return null;
            };
            results.add(pool.submit(reversal));
        }
        start.countDown();
        for (Future<?> r : results) {
            try { r.get(60, TimeUnit.SECONDS); } catch (Exception ignored) { /* o saldo é o que importa */ }
        }
        pool.shutdown();

        // Then: todo o dinheiro voltou, um crédito por saque
        assertThat(balance()).isEqualByComparingTo("1000.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE type = 'CREDIT' AND account_id = ?", Integer.class, accountId))
                .isEqualTo(n);
    }

    @Test
    void fin02_failingTheSamePayoutTwice_creditsOnce() {
        PayoutEntity payout = reservedPayout("100.00");
        jdbc.update("UPDATE accounting.ledger_account SET balance = 900.00 WHERE id = ?", accountId);

        useCase.failPayout(payout, "idem-a", "banco recusou");
        useCase.failPayout(payout, "idem-a", "banco recusou");

        assertThat(balance()).isEqualByComparingTo("1000.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE type = 'CREDIT' AND account_id = ?", Integer.class, accountId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM accounting.payout WHERE id = ?", String.class, payout.getId()))
                .isEqualTo("FAILED");
    }

    /**
     * FIN-04: dois saques simultâneos do mesmo lojista, com chaves de idempotência diferentes. A checagem do caso de
     * uso roda antes da reserva e fora de transação, então as duas requisições passam por ela (simulado aqui: a
     * checagem devolve "nenhum saque em andamento" para as duas). Só o banco pode barrar o segundo.
     */
    @Test
    void fin04_twoSimultaneousWithdrawals_onlyOneIsCreated() throws Exception {
        org.mockito.Mockito.doReturn(false).when(payoutRepository).existsByMerchantIdAndStatusIn(any(), any());
        CountDownLatch bothReserving = new CountDownLatch(1);
        org.mockito.Mockito.when(paymentService.processPixPayout(any(), any(), any())).thenAnswer(inv -> {
            bothReserving.await(5, TimeUnit.SECONDS); // o primeiro saque fica em andamento enquanto o segundo tenta
            return true;
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> results = new ArrayList<>();
        for (String key : List.of("idem-fin04-a", "idem-fin04-b")) {
            results.add(pool.submit(() -> {
                start.await();
                useCase.execute(merchantId, new WithdrawRequest(new BigDecimal("300.00"), "chave@pix"), key);
                return null;
            }));
        }
        start.countDown();
        List<Throwable> errors = new ArrayList<>();
        for (Future<?> r : results) {
            try {
                r.get(30, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                errors.add(e.getCause());
                bothReserving.countDown();
            }
        }
        pool.shutdown();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounting.payout WHERE merchant_id = ?", Integer.class, merchantId))
                .as("um saque só").isEqualTo(1);
        assertThat(balance()).as("um débito só").isEqualByComparingTo("700.00");
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0)).isInstanceOf(orionpay.merchant.domain.excepion.DomainException.class)
                .extracting("code").isEqualTo("ACTIVE_WITHDRAWAL");
    }

    /** Saque PENDING já reservado (como o reserveFunds deixa), sem passar pelo caso de uso. */
    private PayoutEntity reservedPayout(String amount) {
        return reservedPayout(amount, "PENDING");
    }

    private PayoutEntity reservedPayout(String amount, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO accounting.payout (id, amount, created_at, merchant_id, pix_key, status) VALUES (?, ?, now(), ?, 'chave@pix', ?)",
                id, new BigDecimal(amount), merchantId, status);
        PayoutEntity payout = new PayoutEntity();
        payout.setId(id);
        payout.setMerchantId(merchantId);
        payout.setAmount(new BigDecimal(amount));
        payout.setPixKey("chave@pix");
        payout.setStatus(PayoutEntity.PayoutStatus.PENDING);
        return payout;
    }

    private BigDecimal balance() {
        return jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountId);
    }

    private int entries() {
        return jdbc.queryForObject("SELECT count(*) FROM accounting.ledger_entry WHERE account_id = ?", Integer.class, accountId);
    }
}
