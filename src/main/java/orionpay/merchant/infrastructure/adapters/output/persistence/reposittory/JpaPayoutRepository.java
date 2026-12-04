package orionpay.merchant.infrastructure.adapters.output.persistence.reposittory;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PayoutEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface JpaPayoutRepository extends JpaRepository<PayoutEntity, UUID> {
    
    Page<PayoutEntity> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId, Pageable pageable);

    boolean existsByMerchantIdAndStatusIn(UUID merchantId, List<PayoutEntity.PayoutStatus> statuses);

    /** FIN-02: trava a linha do saque (SELECT ... FOR UPDATE) para confirmar/estornar uma única vez. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PayoutEntity p WHERE p.id = :id")
    Optional<PayoutEntity> findByIdForUpdate(@Param("id") UUID id);
}
