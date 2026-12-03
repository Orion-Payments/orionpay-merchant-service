package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.PrepaymentSimulation;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.AnticipationResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PricingEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.SettlementEntryEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPricingRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaSettlementEntryRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Consultas de antecipação (taxa e simulação). A execução fica só no {@link PrepaymentUseCase}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AnticipationService {

    private final JpaSettlementEntryRepository settlementRepository;
    private final JpaPricingRepository pricingRepository;

    public BigDecimal getAnticipationFee(UUID merchantId) {
        return pricingRepository.findByMerchantId(merchantId).stream()
                .map(PricingEntity::getAnticipationFee)
                .filter(fee -> fee != null && fee.compareTo(BigDecimal.ZERO) > 0)
                .findFirst()
                .orElseThrow(() -> new DomainException("Lojista não possui taxa de antecipação configurada.", "PRICING_NOT_FOUND"));
    }

    public AnticipationResponse getAvailableSettlements(UUID merchantId) {
        log.info("Simulando antecipação para Merchant: {}", merchantId);

        BigDecimal monthlyFee = getAnticipationFee(merchantId);

        List<SettlementEntryEntity> availableEntries = settlementRepository.findAvailableForAnticipation(merchantId);
        LocalDate today = LocalDate.now();

        List<AnticipationResponse.AvailableSettlement> items = availableEntries.stream()
                .map(entry -> {
                    long daysToAnticipate = Math.max(0, ChronoUnit.DAYS.between(today, entry.getExpectedSettlementDate().toLocalDate()));

                    // Mesma conta da execução (PrepaymentUseCase): o lojista vê exatamente o custo que será cobrado.
                    BigDecimal cost = new PrepaymentSimulation(entry.getId(), entry.getNetAmount(), monthlyFee,
                            entry.getExpectedSettlementDate().toLocalDate()).calculateCost(today);

                    return AnticipationResponse.AvailableSettlement.builder()
                            .settlementId(entry.getId())
                            .originalSettlementDate(entry.getExpectedSettlementDate())
                            .grossAmount(entry.getAmount())
                            .netAmount(entry.getNetAmount())
                            .anticipationCost(cost)
                            .daysToAnticipate((int) daysToAnticipate)
                            .build();
                }).collect(Collectors.toList());

        BigDecimal totalGross = items.stream().map(AnticipationResponse.AvailableSettlement::getGrossAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCost = items.stream().map(AnticipationResponse.AvailableSettlement::getAnticipationCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalNetOriginal = items.stream().map(AnticipationResponse.AvailableSettlement::getNetAmount).reduce(BigDecimal.ZERO, BigDecimal::add);

        return AnticipationResponse.builder()
                .totalGrossToAnticipate(totalGross)
                .totalCost(totalCost)
                .totalNetToReceive(totalNetOriginal.subtract(totalCost))
                .items(items)
                .build();
    }
}
