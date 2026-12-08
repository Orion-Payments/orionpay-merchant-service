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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.application.ports.output.EventPublisherPort;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.Authorization;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.MerchantRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.PricingRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.TerminalRepositoryAdapter;
import orionpay.merchant.infrastructure.adapters.output.persistence.TransactionRepositoryAdapter;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * FIN-03: a venda negada pelo autorizador precisa ficar gravada, mesmo com a exceção devolvida ao
 * terminal. Banco real porque o defeito é rollback de transação (mock não pega).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, AuthorizeTransactionUseCase.class,
        MerchantRepositoryAdapter.class, TransactionRepositoryAdapter.class,
        PricingRepositoryAdapter.class, TerminalRepositoryAdapter.class,
        AuthorizeTransactionUseCaseIntegrationTest.Mappers.class})
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.create_namespaces=true"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // o caso de uso abre a própria transação, como em produção
class AuthorizeTransactionUseCaseIntegrationTest {

    @Configuration
    @ComponentScan("orionpay.merchant.infrastructure.adapters.output.persistence.mapper")
    static class Mappers {}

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

    @Autowired private AuthorizeTransactionUseCase useCase;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private AcquiringSwitchPort acquiringSwitch;
    @MockitoBean private IdempotencyService idempotencyService;
    @MockitoBean private EventPublisherPort eventPublisher;
    // Gestão de Aceitação: aqui o schema vem do Hibernate (sem a V10); sem stub, todo produto é aceito
    @MockitoBean private MerchantAcceptanceService acceptanceService;

    private UUID merchantId;
    private UUID terminalId;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        terminalId = UUID.randomUUID();
        jdbc.update("INSERT INTO core.terminal (id, created_at, model, serial_number, status, merchant_id) VALUES (?, now(), 'POS', ?, 'ACTIVE', ?)",
                terminalId, "SN-" + merchantId.toString().substring(0, 8), merchantId);
        jdbc.update("INSERT INTO ops.merchant_pricing (id, merchant_id, product_type, mdr_percentage, anticipation_fee, effective_date) VALUES (?, ?, 'CREDIT_A_VISTA', 3.50, 2.50, current_date)",
                UUID.randomUUID(), merchantId);
    }

    @Test
    void shouldPersistDeclinedTransaction_WhenAuthorizerDeclines() {
        // Given: o emissor nega (51 = saldo insuficiente)
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.of(
                Authorization.Result.builder().id(UUID.randomUUID()).responseCode("51").build()));

        // When: o terminal recebe o erro
        assertThatThrownBy(() -> useCase.execute(merchantId, request(), "idem-negada"))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("51");

        // Then: a negada fica no banco, para extrato, conciliação e auditoria
        assertThat(jdbc.queryForObject(
                "SELECT status FROM core.transaction WHERE merchant_id = ?", String.class, merchantId))
                .isEqualTo("DECLINED");
        assertThat(jdbc.queryForObject(
                "SELECT refusal_reason FROM core.transaction WHERE merchant_id = ?", String.class, merchantId))
                .contains("51");
        // DB-05: a venda aponta para o terminal validado (FK core.terminal), não só para o serial
        assertThat(jdbc.queryForObject(
                "SELECT terminal_id FROM core.transaction WHERE merchant_id = ?", UUID.class, merchantId))
                .isEqualTo(terminalId);
    }

    @Test
    void shouldPersistDeclinedTransaction_WhenAuthorizerIsUnreachable() {
        // Given: falha de comunicação com o switch
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.empty());

        // When
        assertThatThrownBy(() -> useCase.execute(merchantId, request(), "idem-sem-switch"))
                .isInstanceOf(DomainException.class);

        // Then
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM core.transaction WHERE merchant_id = ? AND status = 'DECLINED'", Integer.class, merchantId))
                .isEqualTo(1);
    }

    @Test
    void shouldPersistBrandRrn_WhenAuthorizerApproves() {
        // Given: aprovação com NSU, código de autorização e o RRN da bandeira (DE 37, nsu_brand do switch)
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.of(
                Authorization.Result.builder().id(UUID.randomUUID()).responseCode("00")
                        .nsuAcquirer("000123").authorizationCode("A1B2C3").nsuBrand("120513000123").build()));

        // When
        useCase.execute(merchantId, request(), "idem-aprovada");

        // Then (FIN-12): o RRN fica na venda; é a chave da conciliação com a liquidação da Visa (ADR 0004)
        assertThat(jdbc.queryForObject(
                "SELECT rrn FROM core.transaction WHERE merchant_id = ? AND status = 'APPROVED'", String.class, merchantId))
                .isEqualTo("120513000123");
    }

    @Test
    void shouldApproveWithoutRrn_WhenSwitchDoesNotReturnIt() {
        // Given: o switch não devolveu o RRN (só a conciliação depende dele; a autorização segue)
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.of(
                Authorization.Result.builder().id(UUID.randomUUID()).responseCode("00")
                        .nsuAcquirer("000124").authorizationCode("D4E5F6").build()));

        // When
        useCase.execute(merchantId, request(), "idem-sem-rrn");

        // Then
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM core.transaction WHERE merchant_id = ? AND status = 'APPROVED' AND rrn IS NULL",
                Integer.class, merchantId)).isEqualTo(1);
    }

    private TransactionRequest request() {
        return new TransactionRequest(new BigDecimal("10.00"), ProductType.CREDIT_A_VISTA, 1,
                "SN-" + merchantId.toString().substring(0, 8), null, "MANUAL", "VISA", "CLIENTE",
                "4111111111111111", "12/30", "123", null, null, null);
    }
}
