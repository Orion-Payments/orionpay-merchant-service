package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.infrastructure.adapters.output.persistence.MerchantAcceptanceRepository;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Gestão de Aceitação: quais produtos o lojista aceita vender. Produto sem configuração é aceito. A autorização
 * consulta {@link #isRefused} antes de chamar o switch.
 */
@Service
@RequiredArgsConstructor
public class MerchantAcceptanceService {

    public record ProductAcceptance(ProductType productType, boolean accepted) {}

    private final MerchantAcceptanceRepository repository;

    @Transactional(readOnly = true)
    public List<ProductAcceptance> list(UUID merchantId) {
        Map<ProductType, Boolean> saved = repository.findByMerchant(merchantId);
        return Arrays.stream(ProductType.values())
                .map(p -> new ProductAcceptance(p, saved.getOrDefault(p, true)))
                .toList();
    }

    @Transactional
    public List<ProductAcceptance> update(UUID merchantId, List<ProductAcceptance> changes) {
        LocalDateTime now = LocalDateTime.now();
        changes.forEach(c -> repository.upsert(merchantId, c.productType(), c.accepted(), now));
        return list(merchantId);
    }

    /** O lojista desligou este produto. Sem configuração, aceita. */
    @Transactional(readOnly = true)
    public boolean isRefused(UUID merchantId, ProductType productType) {
        return Boolean.FALSE.equals(repository.findByMerchant(merchantId).get(productType));
    }
}
