package orionpay.merchant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DB-05: integridade de core.transaction no schema das migrations (Flyway).
 * - NSU único por terminal e dia, só para NSU real (STAN, 6 dígitos): vendas antigas com o código de resposta
 *   no lugar do NSU (ex.: '00', bug anterior ao DB-05) ficam fora da regra.
 * - valor positivo e líquido nunca maior que o bruto; colunas obrigatórias NOT NULL.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(JpaConfig.class)
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // cada insert com a própria transação
class TransactionIntegrityMigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbc;

    private UUID merchantId;
    private UUID terminalId;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        terminalId = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO core.terminal (id, created_at, model, serial_number, status, merchant_id) VALUES (?, now(), 'POS', ?, 'ACTIVE', ?)",
                terminalId, "SN-" + terminalId.toString().substring(0, 8), merchantId);
    }

    @Test
    void sameRealNsu_sameTerminal_sameDay_isRejected() {
        insert("10.00", "APPROVED", "000172", "2026-12-04 10:00:00");

        assertThatThrownBy(() -> insert("20.00", "APPROVED", "000172", "2026-12-04 18:00:00"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sameRealNsu_onAnotherDay_isAccepted() {
        insert("10.00", "APPROVED", "000172", "2026-12-04 10:00:00");

        assertThatCode(() -> insert("20.00", "APPROVED", "000172", "2026-12-05 10:00:00")).doesNotThrowAnyException();
    }

    @Test
    void legacyResponseCodeInNsu_isOutsideTheRule() {
        insert("10.00", "APPROVED", "00", "2026-09-30 10:00:00");

        assertThatCode(() -> insert("20.00", "APPROVED", "00", "2026-09-30 11:00:00")).doesNotThrowAnyException();
    }

    @Test
    void nonPositiveAmount_isRejected() {
        assertThatThrownBy(() -> insert("0.00", "APPROVED", "000001", "2026-12-04 10:00:00"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void netGreaterThanGross_isRejected() {
        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO core.transaction (id, merchant_id, terminal_id, amount, net_amount, product_type, status, nsu, created_at)
                        VALUES (?, ?, ?, 10.00, 10.01, 'CREDIT_A_VISTA', 'APPROVED', '000002', now())""",
                UUID.randomUUID(), merchantId, terminalId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void missingStatus_isRejected() {
        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO core.transaction (id, merchant_id, terminal_id, amount, product_type, created_at)
                        VALUES (?, ?, ?, 10.00, 'CREDIT_A_VISTA', now())""",
                UUID.randomUUID(), merchantId, terminalId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void insert(String amount, String status, String nsu, String createdAt) {
        jdbc.update("""
                        INSERT INTO core.transaction (id, merchant_id, terminal_id, amount, net_amount, product_type, status, nsu, created_at)
                        VALUES (?, ?, ?, ?::numeric, ?::numeric, 'CREDIT_A_VISTA', ?, ?, ?::timestamp)""",
                UUID.randomUUID(), merchantId, terminalId, amount, amount, status, nsu, createdAt);
    }
}
