package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.application.ports.output.PaymentServicePort;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.config.RedisConfig;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.PixEndToEndIdGenerator;
import orionpay.merchant.infrastructure.adapters.input.rest.controller.WithdrawController;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.WithdrawRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;
import orionpay.merchant.infrastructure.adapters.output.persistence.LedgerRepositoryAdapter;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FIN-05: depois de um timeout do PIX, o cliente repete o pedido com a mesma chave de idempotência.
 * Antes, a chave ficava em PROCESSING por 24 h e a repetição recebia "já está sendo processada" (400).
 * Agora a repetição recebe o mesmo 202; e, quando o payout resolve o saque preso (ADR 0002), o resultado final.
 *
 * Postgres e Redis reais, passando pelo controller (status HTTP e corpo).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, WithdrawController.class, WithdrawMoneyUseCase.class, IdempotencyService.class,
        LedgerRepositoryAdapter.class, PixEndToEndIdGenerator.class,
        WithdrawRetryAfterTimeoutIntegrationTest.Beans.class})
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class WithdrawRetryAfterTimeoutIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    /** Mappers, serviços do saque e o RedisTemplate da aplicação (mesmo serializador), sem a sessão HTTP. */
    @Configuration
    @ComponentScan(basePackages = {
            "orionpay.merchant.infrastructure.adapters.output.persistence.mapper",
            "orionpay.merchant.domain.service.withdraw"})
    static class Beans {
        @Bean
        LettuceConnectionFactory redisConnectionFactory() {
            return new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        }

        @Bean
        RedisTemplate<String, Object> redisTemplate(LettuceConnectionFactory factory) {
            return new RedisConfig().redisTemplate(factory);
        }
    }

    @Autowired private WithdrawController controller;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private PaymentServicePort paymentService;
    @MockitoBean private SecurityContextService securityContext;
    @MockitoBean private GetPayoutHistoryUseCase payoutHistory;

    private UUID merchantId;
    private UUID accountId;
    private final WithdrawRequest request = new WithdrawRequest(new BigDecimal("300.00"), "chave@pix");

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        accountId = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', 'l@t.com', 'ACTIVE', now())",
                merchantId, String.format("%014d", ThreadLocalRandom.current().nextLong(100_000_000_000_000L)));
        jdbc.update("INSERT INTO accounting.ledger_account (id, account_id, merchant_id, account_code, balance, active, version) VALUES (?, ?, ?, ?, 1000.00, true, 0)",
                accountId, UUID.randomUUID(), merchantId, "ACC-" + merchantId.toString().substring(0, 8));
        when(securityContext.getCurrentMerchantId()).thenReturn(merchantId);
        when(paymentService.processPixPayout(any(), any(), any())).thenThrow(new RuntimeException("Read timeout"));
    }

    @Test
    void retryWithSameKey_afterPixTimeout_getsTheSame202() {
        String key = "idem-fin05-" + UUID.randomUUID();

        ResponseEntity<Map<String, String>> first = controller.requestWithdraw(request, key);
        ResponseEntity<Map<String, String>> retry = controller.requestWithdraw(request, key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(retry.getBody()).isEqualTo(first.getBody());
        verify(paymentService, times(1)).processPixPayout(any(), any(), any()); // a repetição não paga de novo
        assertThat(payouts()).isEqualTo(1);
        assertThat(balance()).as("um débito só").isEqualByComparingTo("700.00");
    }

    @Test
    void retryWithSameKey_afterPayoutConfirmedTheWithdrawal_gets200() {
        String key = "idem-fin05-" + UUID.randomUUID();
        controller.requestWithdraw(request, key);

        // o stuckWithdrawalJob do payout confirmou o PIX no banco (ADR 0002)
        jdbc.update("UPDATE accounting.payout SET status = 'COMPLETED', completed_at = now() WHERE merchant_id = ?", merchantId);

        ResponseEntity<Map<String, String>> retry = controller.requestWithdraw(request, key);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(balance()).isEqualByComparingTo("700.00");
    }

    @Test
    void retryWithSameKey_afterPayoutReversedTheWithdrawal_getsTheFailure() {
        String key = "idem-fin05-" + UUID.randomUUID();
        controller.requestWithdraw(request, key);

        // o stuckWithdrawalJob do payout viu que o PIX não saiu e estornou (FAILED + CREDIT)
        jdbc.update("UPDATE accounting.payout SET status = 'FAILED' WHERE merchant_id = ?", merchantId);

        assertThatThrownBy(() -> controller.requestWithdraw(request, key))
                .isInstanceOf(DomainException.class)
                .extracting("code").isEqualTo("PAYOUT_FAILED");
        verify(paymentService, times(1)).processPixPayout(any(), any(), any());
    }

    private int payouts() {
        return jdbc.queryForObject("SELECT count(*) FROM accounting.payout WHERE merchant_id = ?", Integer.class, merchantId);
    }

    private BigDecimal balance() {
        return jdbc.queryForObject("SELECT balance FROM accounting.ledger_account WHERE id = ?", BigDecimal.class, accountId);
    }
}
