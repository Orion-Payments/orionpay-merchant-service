package orionpay.merchant.infrastructure.adapters.output.ratelimit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

/**
 * SEC-05: limite do envio de comprovante por e-mail, para o endpoint não virar disparador de spam.
 * Janela fixa de 1 hora no Redis: até {@value #MAX_PER_TRANSACTION} envios por transação e até
 * {@value #MAX_PER_MERCHANT} por lojista.
 *
 * Se o Redis estiver fora do ar, deixa passar (com alerta no log): um comprovante legítimo não deve ser
 * bloqueado por falha de infraestrutura.
 */
@Slf4j
@Component
public class ReceiptRateLimiter {

    static final int MAX_PER_TRANSACTION = 3;
    static final int MAX_PER_MERCHANT = 10;
    static final Duration WINDOW = Duration.ofHours(1);

    private final StringRedisTemplate redis;

    public ReceiptRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** @return true se o envio está dentro do limite (e o conta); false se estourou. */
    public boolean tryAcquire(UUID merchantId, UUID transactionId) {
        try {
            long byMerchant = increment("ratelimit:receipt:merchant:" + merchantId);
            long byTransaction = increment("ratelimit:receipt:transaction:" + transactionId);
            if (byMerchant > MAX_PER_MERCHANT || byTransaction > MAX_PER_TRANSACTION) {
                log.warn("Limite de envio de comprovante atingido: merchant {} ({}), transação {} ({})",
                        merchantId, byMerchant, transactionId, byTransaction);
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            log.warn("Redis indisponível para o limite de comprovante; envio liberado: {}", e.getMessage());
            return true;
        }
    }

    private long increment(String key) {
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, WINDOW); // primeira ocorrência abre a janela
        }
        return count == null ? 0L : count;
    }
}
