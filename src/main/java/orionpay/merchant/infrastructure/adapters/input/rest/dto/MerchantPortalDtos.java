package orionpay.merchant.infrastructure.adapters.input.rest.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import orionpay.merchant.domain.model.enums.ProductType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Contratos das telas de perfil, taxas e Gestão de Aceitação do portal do lojista. */
public final class MerchantPortalDtos {

    private MerchantPortalDtos() {}

    /** Dados do estabelecimento. A conta de destino dos saques vai mascarada. */
    public record MerchantProfileResponse(
            UUID merchantId,
            String legalName,
            String document,
            String email,
            String status,
            String statusDescription,
            LocalDateTime createdAt,
            Address address,
            BankAccount bankAccount
    ) {}

    public record Address(String street, String number, String complement, String neighborhood,
                          String city, String state, String zipCode) {}

    public record BankAccount(String bankCode, String branch, String accountMasked, String accountType) {}

    /** Taxa vigente por bandeira e produto, com o prazo de recebimento e se o produto está aceito. */
    public record PricingResponse(
            String brand,
            String productType,
            String productDescription,
            BigDecimal mdrPercentage,
            BigDecimal anticipationFee,
            int settlementDays,
            LocalDate effectiveDate,
            boolean accepted
    ) {}

    public record AcceptanceItem(@NotNull ProductType productType, @NotNull Boolean accepted) {}

    public record ConfigsResponse(List<AcceptanceView> acceptance) {}

    public record AcceptanceView(String productType, String description, boolean accepted) {}

    public record UpdateConfigsRequest(@NotEmpty List<@Valid AcceptanceItem> acceptance) {}
}
