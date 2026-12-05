package orionpay.merchant;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.config.JpaConfig;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DB-04: o banco rejeita journal novo desbalanceado (no COMMIT), venha de qualquer serviço.
 * Schema real das migrations (Flyway).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(JpaConfig.class)
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DoubleEntryMigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID merchantAccount;
    private UUID houseSettlement;

    @BeforeEach
    void setUp() {
        UUID merchantId = UUID.randomUUID();
        merchantAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO accounting.ledger_account (id, account_code, balance, account_id, merchant_id, version, kind) VALUES (?, ?, 0, ?, ?, 0, 'MERCHANT')",
                merchantAccount, "ACC-" + merchantAccount, UUID.randomUUID(), merchantId);
        houseSettlement = jdbc.queryForObject("SELECT id FROM accounting.ledger_account WHERE account_code = 'HOUSE_SETTLEMENT'", UUID.class);
    }

    @Test
    void houseAccountsExist() {
        assertThat(jdbc.queryForList("SELECT account_code FROM accounting.ledger_account WHERE kind = 'HOUSE' ORDER BY 1", String.class))
                .containsExactly("HOUSE_ANTICIPATION", "HOUSE_FEE_REVENUE", "HOUSE_PAYOUT", "HOUSE_REFUND", "HOUSE_SETTLEMENT");
    }

    @Test
    void balancedJournal_isAccepted() {
        assertThatCode(() -> inTransaction(journal -> {
            entry(journal, merchantAccount, "100.00", "CREDIT", "C");
            entry(journal, houseSettlement, "100.00", "DEBIT", "D");
        })).doesNotThrowAnyException();
    }

    @Test
    void singleSidedJournal_isRejectedOnCommit() {
        assertThatThrownBy(() -> inTransaction(journal -> entry(journal, merchantAccount, "100.00", "CREDIT", "C")))
                .hasStackTraceContaining("desbalanceado");
    }

    @Test
    void debitsDifferentFromCredits_isRejectedOnCommit() {
        assertThatThrownBy(() -> inTransaction(journal -> {
            entry(journal, merchantAccount, "100.00", "CREDIT", "C");
            entry(journal, houseSettlement, "99.99", "DEBIT", "D");
        })).hasStackTraceContaining("desbalanceado");
    }

    @Test
    void legacyJournal_isOutsideTheRule() {
        assertThatCode(() -> inTransaction(journal -> {
            jdbc.update("UPDATE accounting.journal SET legacy = true WHERE id = ?", journal);
            jdbc.update("INSERT INTO accounting.ledger_entry (id, amount, type, journal_id, account_id, available_at) VALUES (?, 50.00, 'CREDIT', ?, ?, now())",
                    UUID.randomUUID(), journal, merchantAccount);
        })).doesNotThrowAnyException();
    }

    @Test
    void auditJob_findsUnbalancedJournalThatBypassedTheTrigger() {
        var job = new orionpay.merchant.infrastructure.adapters.output.persistence.audit.JournalBalanceAuditJob(jdbc);
        UUID[] bypassed = new UUID[1];
        // Carga que desliga triggers (session_replication_role = replica): a trigger não roda, o job precisa achar.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            bypassed[0] = UUID.randomUUID();
            jdbc.update("INSERT INTO accounting.journal (id, created_at, description, reference_id, reference_type) VALUES (?, now(), 'carga', ?, 'TEST')",
                    bypassed[0], UUID.randomUUID());
            entry(bypassed[0], merchantAccount, "70.00", "CREDIT", "C");
        });
        inTransaction(journal -> {
            entry(journal, merchantAccount, "10.00", "CREDIT", "C");
            entry(journal, houseSettlement, "10.00", "DEBIT", "D");
        });

        assertThat(job.findUnbalancedJournals()).containsExactly(bypassed[0]);
    }

    private void inTransaction(java.util.function.Consumer<UUID> work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UUID journal = UUID.randomUUID();
            jdbc.update("INSERT INTO accounting.journal (id, created_at, description, reference_id, reference_type) VALUES (?, now(), 'teste', ?, 'TEST')",
                    journal, UUID.randomUUID());
            work.accept(journal);
        });
    }

    private void entry(UUID journal, UUID account, String amount, String type, String side) {
        jdbc.update("INSERT INTO accounting.ledger_entry (id, amount, type, journal_id, account_id, available_at, side) VALUES (?, ?, ?, ?, ?, now(), ?)",
                UUID.randomUUID(), new BigDecimal(amount), type, journal, account, side);
    }
}
