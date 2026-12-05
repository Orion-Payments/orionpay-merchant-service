package orionpay.merchant.infrastructure.adapters.output.persistence;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaLedgerEntryRepository;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.model.enums.EntryType;
import orionpay.merchant.infrastructure.adapters.output.persistence.mapper.LedgerMapperImpl;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DB-01: o banco rejeita o segundo lançamento do mesmo fato (mesmo tipo + mesma referência).
 * Roda contra Postgres real com o índice da migration db/migration/V2__ledger_reference_key.sql.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, LedgerRepositoryAdapter.class, LedgerMapperImpl.class})
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.create_namespaces=true"
})
@Sql(scripts = "classpath:db/migration/V2__ledger_reference_key.sql")
class LedgerRepositoryAdapterTest {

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

    @Autowired private LedgerRepositoryAdapter adapter;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired private JpaLedgerEntryRepository ledgerEntryRepository; // flush com tradução de exceção do Spring, como na aplicação

    private LedgerAccount account;

    @BeforeEach
    void setUp() {
        UUID merchantId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista Teste', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        account = LedgerAccount.create(UUID.randomUUID(), merchantId, "ACC-" + merchantId.toString().substring(0, 8), BigDecimal.ZERO);
        adapter.saveAccount(account);
        account = adapter.findByMerchantId(merchantId).orElseThrow();
    }

    @Test
    void shouldRejectSecondEntry_WhenSameTypeAndReference() {
        // Given: o crédito de um fato já foi gravado
        UUID reference = UUID.randomUUID();
        adapter.saveEntry(account, new BigDecimal("96.50"), EntryType.CREDIT, "Crédito", reference, LocalDateTime.now());

        // When / Then: o mesmo crédito de novo é rejeitado pelo banco
        assertThatThrownBy(() -> {
            adapter.saveEntry(account, new BigDecimal("96.50"), EntryType.CREDIT, "Crédito repetido", reference, LocalDateTime.now());
            ledgerEntryRepository.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldAcceptDifferentTypes_WhenSameReference() {
        // Given: antecipação grava crédito e taxa com a mesma referência (o lote)
        UUID batch = UUID.randomUUID();

        // When
        adapter.saveEntry(account, new BigDecimal("90.00"), EntryType.PREPAYMENT_CREDIT, "Crédito", batch, LocalDateTime.now());
        adapter.saveEntry(account, new BigDecimal("10.00"), EntryType.PREPAYMENT_FEE, "Taxa", batch, LocalDateTime.now());
        ledgerEntryRepository.flush();

        // Then
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM accounting.ledger_entry WHERE correlation_id = ?", Integer.class, batch);
        assertThat(count).isEqualTo(2);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // cada thread com a própria transação, como em produção
    void shouldNeverOverdraw_WhenWithdrawalsRunConcurrently() throws Exception {
        org.springframework.transaction.support.TransactionTemplate tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        // Given: saldo liberado de R$ 100,00 e 10 saques simultâneos de R$ 30,00
        jdbcTemplate.update("UPDATE accounting.ledger_account SET balance = 100.00 WHERE id = ?", account.getAccountId());
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                // FIN-01: o débito exige a transação de quem chama (Propagation.MANDATORY), como no WithdrawalLedgerService
                return tx.execute(status -> adapter.deductBalanceAtomic(account.getMerchantId(), new BigDecimal("30.00")));
            }));
        }

        // When
        start.countDown();
        int succeeded = 0;
        for (Future<Integer> r : results) {
            succeeded += r.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        // Then: só 3 saques cabem; o saldo nunca fica negativo
        BigDecimal balance = jdbcTemplate.queryForObject(
                "SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, account.getAccountId());
        assertThat(succeeded).isEqualTo(3);
        assertThat(balance).isEqualByComparingTo("10.00");
    }
}
