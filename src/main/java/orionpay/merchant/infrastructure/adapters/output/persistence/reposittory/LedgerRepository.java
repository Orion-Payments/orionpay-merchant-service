package orionpay.merchant.infrastructure.adapters.output.persistence.reposittory;

import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.model.enums.EntryType;
import orionpay.merchant.infrastructure.adapters.output.persistence.projection.LedgerBalanceProjection;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

public interface LedgerRepository {
    Optional<LedgerAccount> findByMerchantId(UUID merchantId);

    void saveAccount(LedgerAccount account);

    void saveEntry(LedgerAccount account, BigDecimal amount, EntryType type, String description, UUID correlationId, LocalDateTime availableAt);

    /**
     * DB-04: contrapartida numa conta da casa, no MESMO journal do lançamento do lojista (journal por correlationId).
     * {@code type} é o tipo do fato (o mesmo do lançamento do lojista, para rastrear); {@code side} é o lado na conta da casa.
     * Chave: '&lt;TIPO&gt;:&lt;correlation_id&gt;:&lt;código da conta da casa&gt;'.
     */
    void saveHouseEntry(orionpay.merchant.domain.model.enums.HouseAccount house, BigDecimal amount, EntryType type, char side, String description, UUID correlationId);

    BigDecimal findAvailableBalance(UUID merchantId);
    BigDecimal findFutureReceivables(UUID merchantId);
    BigDecimal findRealAvailableBalance(UUID merchantId);

    // Novo método otimizado
    LedgerBalanceProjection getLedgerBalances(UUID merchantId);

    // Novo método para dedução atômica
    int deductBalanceAtomic(UUID merchantId, BigDecimal amount);

    /** FIN-02: UPDATE balance = balance + valor. Exige transação de quem chama. */
    int creditBalanceAtomic(UUID merchantId, BigDecimal amount);
}