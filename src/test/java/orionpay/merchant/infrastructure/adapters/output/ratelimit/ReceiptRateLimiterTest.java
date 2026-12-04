package orionpay.merchant.infrastructure.adapters.output.ratelimit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-05: limite de envio de comprovante por e-mail (anti-spam), contra Redis real.
 * Janela de 1 hora: até 3 envios por transação e até 10 por lojista.
 */
@Testcontainers
class ReceiptRateLimiterTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static LettuceConnectionFactory connectionFactory;
    static StringRedisTemplate redisTemplate;

    ReceiptRateLimiter limiter;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
    }

    @AfterAll
    static void close() {
        connectionFactory.destroy();
    }

    @BeforeEach
    void setUp() {
        limiter = new ReceiptRateLimiter(redisTemplate);
    }

    @Test
    void allowsThreeSendsPerTransaction_thenBlocks() {
        UUID merchant = UUID.randomUUID();
        UUID transaction = UUID.randomUUID();

        assertThat(limiter.tryAcquire(merchant, transaction)).isTrue();
        assertThat(limiter.tryAcquire(merchant, transaction)).isTrue();
        assertThat(limiter.tryAcquire(merchant, transaction)).isTrue();
        assertThat(limiter.tryAcquire(merchant, transaction)).as("4º envio da mesma transação na hora").isFalse();
    }

    @Test
    void allowsTenSendsPerMerchant_acrossTransactions_thenBlocks() {
        UUID merchant = UUID.randomUUID();
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.tryAcquire(merchant, UUID.randomUUID())).isTrue();
        }
        assertThat(limiter.tryAcquire(merchant, UUID.randomUUID())).as("11º envio do lojista na hora").isFalse();
    }

    @Test
    void limitsAreIndependentPerMerchant() {
        UUID merchantA = UUID.randomUUID();
        for (int i = 0; i < 10; i++) {
            limiter.tryAcquire(merchantA, UUID.randomUUID());
        }

        assertThat(limiter.tryAcquire(UUID.randomUUID(), UUID.randomUUID())).isTrue();
    }

    @Test
    void countersExpireWithinTheHour() {
        UUID merchant = UUID.randomUUID();
        UUID transaction = UUID.randomUUID();
        limiter.tryAcquire(merchant, transaction);

        Long ttl = redisTemplate.getExpire("ratelimit:receipt:merchant:" + merchant);
        assertThat(ttl).isBetween(1L, 3600L);
    }
}
