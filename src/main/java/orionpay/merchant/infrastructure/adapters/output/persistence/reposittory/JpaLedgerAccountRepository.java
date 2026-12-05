package orionpay.merchant.infrastructure.adapters.output.persistence.reposittory;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.LedgerAccountEntity;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface JpaLedgerAccountRepository extends JpaRepository<LedgerAccountEntity, UUID> {
    Optional<LedgerAccountEntity> findByMerchantId(UUID merchantId);

    /** DB-04: contas da casa pelo código (HOUSE_SETTLEMENT, HOUSE_PAYOUT...). */
    Optional<LedgerAccountEntity> findByAccountCode(String accountCode);

    // Query para buscar saldo de forma atômica se necessário
    @Query("SELECT l.balance FROM LedgerAccountEntity l WHERE l.merchantId = :merchantId")
    BigDecimal getBalance(@Param("merchantId") UUID merchantId);

    @Modifying
    @Query("UPDATE LedgerAccountEntity a SET a.balance = a.balance - :amount, a.version = a.version + 1, a.lastUpdate = CURRENT_TIMESTAMP WHERE a.merchantId = :merchantId AND a.balance >= :amount")
    int deductBalanceAtomic(@Param("merchantId") UUID merchantId, @Param("amount") BigDecimal amount);

    /** FIN-02: crédito atômico, simétrico ao débito (sem ler-alterar-gravar). */
    @Modifying
    @Query("UPDATE LedgerAccountEntity a SET a.balance = a.balance + :amount, a.version = a.version + 1, a.lastUpdate = CURRENT_TIMESTAMP WHERE a.merchantId = :merchantId")
    int creditBalanceAtomic(@Param("merchantId") UUID merchantId, @Param("amount") BigDecimal amount);
}