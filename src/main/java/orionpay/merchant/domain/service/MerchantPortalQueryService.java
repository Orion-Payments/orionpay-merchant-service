package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.AcceptanceView;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.Address;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.BankAccount;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.MerchantProfileResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.PricingResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.AddressEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.BankAccountEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.MerchantEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PricingEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaMerchantRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPricingRepository;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Leituras das telas de perfil, taxas e aceitação do portal. Quem chama já conferiu que o {@code merchantId} é o do
 * token (o controller usa {@code SecurityContextService.assertCanAccessMerchant}).
 */
@Service
@RequiredArgsConstructor
public class MerchantPortalQueryService {

    private final JpaMerchantRepository merchantRepository;
    private final JpaPricingRepository pricingRepository;
    private final MerchantAcceptanceService acceptanceService;

    @Transactional(readOnly = true)
    public MerchantProfileResponse profile(UUID merchantId) {
        MerchantEntity m = merchantRepository.findById(merchantId)
                .orElseThrow(() -> new DomainException("Lojista não encontrado.", "MERCHANT_NOT_FOUND"));
        return new MerchantProfileResponse(
                m.getId(),
                m.getLegalName(),
                m.getDocument(),
                m.getEmail(),
                m.getStatus() != null ? m.getStatus().name() : null,
                m.getStatus() != null ? m.getStatus().getDescription() : null,
                m.getCreatedAt(),
                toAddress(m.getAddress()),
                toBankAccount(m.getBankAccount()));
    }

    /** Taxa vigente (a de data de vigência mais recente) por produto e bandeira. */
    @Transactional(readOnly = true)
    public List<PricingResponse> pricing(UUID merchantId) {
        Map<ProductType, Boolean> accepted = acceptanceService.list(merchantId).stream()
                .collect(Collectors.toMap(MerchantAcceptanceService.ProductAcceptance::productType,
                        MerchantAcceptanceService.ProductAcceptance::accepted));

        Map<String, PricingEntity> current = new LinkedHashMap<>();
        pricingRepository.findByMerchantId(merchantId).stream()
                .filter(p -> p.getProductType() != null)
                .sorted(Comparator.comparing(PricingEntity::getEffectiveDate, Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(p -> current.put(p.getProductType() + "|" + p.getBrand(), p)); // a mais recente sobrescreve

        return current.values().stream()
                .sorted(Comparator.comparing((PricingEntity p) -> p.getProductType().ordinal())
                        .thenComparing(p -> String.valueOf(p.getBrand())))
                .map(p -> new PricingResponse(
                        p.getBrand(),
                        p.getProductType().name(),
                        p.getProductType().getDescription(),
                        p.getMdrPercentage(),
                        p.getAnticipationFee(),
                        p.getProductType().getSettlementDays(),
                        p.getEffectiveDate(),
                        accepted.getOrDefault(p.getProductType(), true)))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AcceptanceView> acceptance(UUID merchantId) {
        return acceptanceService.list(merchantId).stream()
                .map(a -> new AcceptanceView(a.productType().name(), a.productType().getDescription(), a.accepted()))
                .toList();
    }

    private static Address toAddress(AddressEntity a) {
        if (a == null) return null;
        return new Address(a.getStreet(), a.getNumber(), a.getComplement(), a.getNeighborhood(),
                a.getCity(), a.getState(), a.getZipCode());
    }

    /** Conta de destino dos saques com só os 2 últimos dígitos e o dígito: "***89-0". */
    private static BankAccount toBankAccount(BankAccountEntity b) {
        if (b == null) return null;
        String account = b.getAccount() == null ? "" : b.getAccount();
        String tail = account.length() <= 2 ? account : account.substring(account.length() - 2);
        String digit = b.getAccountDigit() == null || b.getAccountDigit().isBlank() ? "" : "-" + b.getAccountDigit();
        return new BankAccount(b.getBankCode(), b.getBranch(), "***" + tail + digit,
                b.getAccountType() != null ? b.getAccountType().name() : null);
    }
}
