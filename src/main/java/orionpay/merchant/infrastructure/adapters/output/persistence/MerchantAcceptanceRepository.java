package orionpay.merchant.infrastructure.adapters.output.persistence;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import orionpay.merchant.domain.model.enums.ProductType;

import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * Produtos que o lojista desligou na Gestão de Aceitação ({@code ops.merchant_acceptance}, V10).
 * Sem linha para o produto = aceito.
 */
@Repository
@RequiredArgsConstructor
public class MerchantAcceptanceRepository {

    private final JdbcTemplate jdbc;

    public Map<ProductType, Boolean> findByMerchant(UUID merchantId) {
        Map<ProductType, Boolean> result = new EnumMap<>(ProductType.class);
        jdbc.query("SELECT product_type, accepted FROM ops.merchant_acceptance WHERE merchant_id = ?",
                rs -> {
                    result.put(ProductType.valueOf(rs.getString("product_type")), rs.getBoolean("accepted"));
                }, merchantId);
        return result;
    }

    public void upsert(UUID merchantId, ProductType productType, boolean accepted, LocalDateTime now) {
        jdbc.update("""
                INSERT INTO ops.merchant_acceptance (merchant_id, product_type, accepted, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (merchant_id, product_type)
                DO UPDATE SET accepted = EXCLUDED.accepted, updated_at = EXCLUDED.updated_at
                """, merchantId, productType.name(), accepted, now);
    }
}
