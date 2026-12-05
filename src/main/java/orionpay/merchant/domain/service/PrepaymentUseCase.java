package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.SettlementNotFoundException;
import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.model.PrepaymentSimulation;
import orionpay.merchant.domain.model.enums.EntryType;
import orionpay.merchant.domain.model.enums.HouseAccount;
import orionpay.merchant.domain.model.enums.SettlementStatus;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.AnticipationRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PricingEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.SettlementEntryEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPricingRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaSettlementEntryRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.LedgerRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Único fluxo de antecipação de recebíveis.
 *
 * Por parcela: trava a linha, valida (dono, SCHEDULED, não antecipada), aplica o custo de
 * {@link PrepaymentSimulation} (a mesma conta da simulação) e credita o líquido no saldo.
 * Os lançamentos referenciam a PARCELA ('PREPAYMENT_CREDIT:<id>' / 'PREPAYMENT_FEE:<id>'),
 * então a chave única do razão impede antecipar a mesma parcela duas vezes (ADR 0001).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PrepaymentUseCase {

    private final JpaSettlementEntryRepository settlementRepository;
    private final JpaPricingRepository pricingRepository;
    private final LedgerRepository ledgerRepository;

    @Transactional(rollbackFor = Exception.class)
    @CacheEvict(value = "dashboard_summary", key = "#merchantId")
    public void execute(UUID merchantId, AnticipationRequest request) {
        UUID batchId = UUID.randomUUID(); // só para rastrear o pedido nos logs e descrições
        log.info("Executando Lote de Antecipação: {} | Merchant: {} | Parcelas: {}", batchId, merchantId, request.settlementIds().size());

        BigDecimal monthlyFee = getAnticipationFee(merchantId);
        LocalDate today = LocalDate.now();
        LedgerAccount account = null;
        BigDecimal totalNetToClient = BigDecimal.ZERO;

        for (UUID settlementId : request.settlementIds()) {
            SettlementEntryEntity entry = settlementRepository.findByIdForUpdate(settlementId)
                    .orElseThrow(() -> new SettlementNotFoundException(settlementId));

            validateEligibility(entry, merchantId);

            PrepaymentSimulation simulation = new PrepaymentSimulation(
                    entry.getId(), entry.getNetAmount(), monthlyFee, entry.getExpectedSettlementDate().toLocalDate());
            BigDecimal cost = simulation.calculateCost(today);
            BigDecimal netFinal = simulation.calculateNetFinal(today);

            entry.setAnticipated(true);
            entry.setStatus(SettlementStatus.ANTICIPATED);
            entry.setNetAmount(netFinal);
            entry.setExpectedSettlementDate(LocalDateTime.now());
            settlementRepository.save(entry);

            if (account == null) {
                account = ledgerRepository.findByMerchantId(merchantId)
                        .orElseThrow(() -> new DomainException("Conta contábil não encontrada."));
            }
            registerLedgerEntries(account, entry.getId(), netFinal, cost, batchId);
            totalNetToClient = totalNetToClient.add(netFinal);
        }

        if (account != null) {
            ledgerRepository.saveAccount(account);
        }
        log.info("Lote {} finalizado. Crédito Lojista: R$ {}", batchId, totalNetToClient);
    }

    /**
     * Crédito do líquido (aumenta o saldo) e registro da taxa retida, ambos referenciando a parcela.
     * A taxa é informativa: o saldo recebe só o líquido, já descontado dela.
     */
    private void registerLedgerEntries(LedgerAccount account, UUID settlementId, BigDecimal netClient,
                                       BigDecimal feeOrion, UUID batchId) {
        account.applyEntry(netClient, EntryType.PREPAYMENT_CREDIT);
        ledgerRepository.saveEntry(account, netClient, EntryType.PREPAYMENT_CREDIT,
                "Crédito de Antecipação - Parcela: " + settlementId + " - Lote: " + batchId, settlementId, LocalDateTime.now());
        // DB-04: partida dobrada. Lojista C líquido; receita de taxa C; antecipação concedida D bruto (líquido + taxa).
        // A taxa sai da conta do lojista (era só registro lá; FIN-08) e vai para a receita de taxas.
        if (feeOrion.compareTo(BigDecimal.ZERO) > 0) {
            ledgerRepository.saveHouseEntry(HouseAccount.FEE_REVENUE, feeOrion, EntryType.PREPAYMENT_FEE, 'C',
                    "Custo de Antecipação - Parcela: " + settlementId + " - Lote: " + batchId, settlementId);
        }
        ledgerRepository.saveHouseEntry(HouseAccount.ANTICIPATION, netClient.add(feeOrion), EntryType.PREPAYMENT_CREDIT, 'D',
                "Antecipação concedida - Parcela: " + settlementId + " - Lote: " + batchId, settlementId);
    }

    private void validateEligibility(SettlementEntryEntity entry, UUID merchantId) {
        if (!entry.getMerchantId().equals(merchantId)) {
            throw new SettlementNotFoundException(entry.getId()); // não revela parcela de outro lojista
        }
        if (Boolean.TRUE.equals(entry.getAnticipated())) {
            throw new DomainException("Já antecipado.");
        }
        if (entry.getStatus() != SettlementStatus.SCHEDULED) {
            throw new DomainException("Status inválido.");
        }
    }

    private BigDecimal getAnticipationFee(UUID merchantId) {
        return pricingRepository.findByMerchantId(merchantId).stream()
                .map(PricingEntity::getAnticipationFee)
                .filter(fee -> fee != null && fee.compareTo(BigDecimal.ZERO) > 0)
                .findFirst()
                .orElseThrow(() -> new DomainException("Taxa de antecipação não definida."));
    }
}
