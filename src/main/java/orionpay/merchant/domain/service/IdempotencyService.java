package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.IdempotencyResult;

import java.time.Duration;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private final RedisTemplate<String, Object> redisTemplate;
    private static final String KEY_PREFIX = "idemp:";
    private static final Duration TTL = Duration.ofHours(24);
    /** Saque aguardando confirmação do banco após timeout do PIX (FIN-05). */
    public static final String PENDING_CONFIRMATION = "PENDING_CONFIRMATION";

    public IdempotencyResult checkAndLock(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }

        String redisKey = KEY_PREFIX + idempotencyKey;

        IdempotencyResult initialResult = new IdempotencyResult("PROCESSING", null, null);
        Boolean success = redisTemplate.opsForValue().setIfAbsent(redisKey, initialResult, TTL);

        if (Boolean.TRUE.equals(success)) {
            log.info("Chave de idempotência bloqueada: {}", idempotencyKey);
            return null;
        }

        IdempotencyResult existing = (IdempotencyResult) redisTemplate.opsForValue().get(redisKey);
        
        if (existing == null) {
            return null; 
        }

        if ("PROCESSING".equals(existing.getStatus())) {
            throw new DomainException("Esta requisição já está sendo processada.", "DUPLICATE_REQUEST_PROCESSING");
        }

        log.info("Retornando resposta em cache para chave: {}", idempotencyKey);
        return existing;
    }

    public void saveSuccess(String idempotencyKey, Object responseBody) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return;
        
        String redisKey = KEY_PREFIX + idempotencyKey;
        IdempotencyResult result = new IdempotencyResult("SUCCESS", responseBody, null);
        redisTemplate.opsForValue().set(redisKey, result, TTL);
    }

    public void saveError(String idempotencyKey, String errorMessage) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return;

        String redisKey = KEY_PREFIX + idempotencyKey;
        IdempotencyResult result = new IdempotencyResult("ERROR", null, errorMessage);
        redisTemplate.opsForValue().set(redisKey, result, TTL);
    }
    
    /**
     * FIN-05: o PIX deu timeout e o saque ficou aguardando o banco. A repetição com a mesma chave recebe o mesmo
     * 202 (e não "já está sendo processada"); o id do saque fica guardado para conferir se o payout já resolveu.
     */
    public void savePendingConfirmation(String idempotencyKey, UUID payoutId) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return;

        String redisKey = KEY_PREFIX + idempotencyKey;
        IdempotencyResult result = new IdempotencyResult(PENDING_CONFIRMATION, payoutId.toString(), null);
        redisTemplate.opsForValue().set(redisKey, result, TTL);
    }

    public void releaseLock(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return;
        redisTemplate.delete(KEY_PREFIX + idempotencyKey);
    }
}