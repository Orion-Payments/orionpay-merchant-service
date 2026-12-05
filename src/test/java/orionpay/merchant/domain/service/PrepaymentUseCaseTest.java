package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.excepion.SettlementNotFoundException;
import orionpay.merchant.domain.model.enums.EntryType;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyChar;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PrepaymentUseCaseTest {

    @Mock
    private JpaSettlementEntryRepository settlementRepository;
    @Mock
    private JpaPricingRepository pricingRepository;
    @Mock
    private LedgerRepository ledgerRepository;

    @InjectMocks
    private PrepaymentUseCase useCase;

    private UUID merchantId;
    private UUID settlementId;
    private SettlementEntryEntity entry;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        settlementId = UUID.randomUUID();
        
        entry = new SettlementEntryEntity();
        entry.setId(settlementId);
        entry.setMerchantId(merchantId);
        entry.setNetAmount(new BigDecimal("1000.00"));
        entry.setStatus(SettlementStatus.SCHEDULED);
        entry.setExpectedSettlementDate(LocalDateTime.now().plusDays(30));
        entry.setAnticipated(false);
    }

    @Test
    void execute_ShouldProcessAnticipationAndCreditLedger() {
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        PricingEntity pricing = new PricingEntity();
        pricing.setAnticipationFee(new BigDecimal("2.5")); // 2.5% a.m

        LedgerAccount account = LedgerAccount.create(UUID.randomUUID(), merchantId, "123", BigDecimal.ZERO);

        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of(pricing));
        when(settlementRepository.findByIdForUpdate(settlementId)).thenReturn(Optional.of(entry));
        when(ledgerRepository.findByMerchantId(merchantId)).thenReturn(Optional.of(account));

        useCase.execute(merchantId, request);

        assertThat(entry.getAnticipated()).isTrue();
        assertThat(entry.getStatus()).isEqualTo(SettlementStatus.ANTICIPATED);
        
        verify(settlementRepository).save(entry);
        verify(ledgerRepository).saveAccount(account);
        // DB-04: só o crédito líquido vai na conta do lojista; taxa e antecipação concedida vão para contas da casa
        verify(ledgerRepository, times(1)).saveEntry(any(), any(), any(), anyString(), any(), any());
        verify(ledgerRepository, times(2)).saveHouseEntry(any(), any(), any(), anyChar(), anyString(), any());
    }

    @Test
    void execute_ShouldThrowDomainException_WhenFeeNotDefined() {
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of());

        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request));
        assertThat(ex.getMessage()).isEqualTo("Taxa de antecipação não definida.");
    }

    @Test
    void shouldThrowNotFound_WhenInstallmentBelongsToAnotherMerchant() {
        // Given: parcela de outro lojista (mesma regra do SEC-04: não revela que existe)
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        PricingEntity pricing = new PricingEntity();
        pricing.setAnticipationFee(new BigDecimal("2.5"));
        entry.setMerchantId(UUID.randomUUID());
        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of(pricing));
        when(settlementRepository.findByIdForUpdate(settlementId)).thenReturn(Optional.of(entry));

        // When / Then
        assertThrows(SettlementNotFoundException.class, () -> useCase.execute(merchantId, request));
        verify(ledgerRepository, never()).saveEntry(any(), any(), any(), any(), any(), any());
    }

    @Test
    void execute_ShouldThrowDomainException_WhenAlreadyAnticipated() {
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        PricingEntity pricing = new PricingEntity();
        pricing.setAnticipationFee(new BigDecimal("2.5"));

        entry.setAnticipated(true); // Already anticipated

        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of(pricing));
        when(settlementRepository.findByIdForUpdate(settlementId)).thenReturn(Optional.of(entry));

        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request));
        assertThat(ex.getMessage()).isEqualTo("Já antecipado.");
    }

    // ---------------------------------------------------------------- referência da parcela, não de lote aleatório

    @Test
    void shouldUseInstallmentAsLedgerReference_WhenAnticipating() {
        // Given
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        PricingEntity pricing = new PricingEntity();
        pricing.setAnticipationFee(new BigDecimal("2.5"));
        LedgerAccount account = LedgerAccount.create(UUID.randomUUID(), merchantId, "123", BigDecimal.ZERO);
        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of(pricing));
        when(settlementRepository.findByIdForUpdate(settlementId)).thenReturn(Optional.of(entry));
        when(ledgerRepository.findByMerchantId(merchantId)).thenReturn(Optional.of(account));

        // When
        useCase.execute(merchantId, request);

        // Then: crédito e taxa referenciam a parcela; a chave única do banco impede antecipá-la de novo
        verify(ledgerRepository).saveEntry(eq(account), any(), eq(EntryType.PREPAYMENT_CREDIT), anyString(), eq(settlementId), any());
        verify(ledgerRepository).saveHouseEntry(eq(orionpay.merchant.domain.model.enums.HouseAccount.FEE_REVENUE), any(), eq(EntryType.PREPAYMENT_FEE), eq('C'), anyString(), eq(settlementId));
    }

    @Test
    void shouldCreditNetAfterFee_WhenAnticipating() {
        // Given: R$ 1.000,00 líquidos, 30 dias, 2,5% a.m. → custo R$ 25,00 (mesma conta da simulação)
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        PricingEntity pricing = new PricingEntity();
        pricing.setAnticipationFee(new BigDecimal("2.5"));
        entry.setExpectedSettlementDate(LocalDate.now().plusDays(30).atStartOfDay());
        LedgerAccount account = LedgerAccount.create(UUID.randomUUID(), merchantId, "123", BigDecimal.ZERO);
        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of(pricing));
        when(settlementRepository.findByIdForUpdate(settlementId)).thenReturn(Optional.of(entry));
        when(ledgerRepository.findByMerchantId(merchantId)).thenReturn(Optional.of(account));

        // When
        useCase.execute(merchantId, request);

        // Then
        assertThat(account.getBalance()).isEqualByComparingTo("975.00");
        verify(ledgerRepository).saveEntry(eq(account), eq(new BigDecimal("975.00")), eq(EntryType.PREPAYMENT_CREDIT), anyString(), eq(settlementId), any());
        // DB-04: taxa na receita (C) e antecipação concedida pelo bruto (D = 975 + 25): journal balanceado
        verify(ledgerRepository).saveHouseEntry(eq(orionpay.merchant.domain.model.enums.HouseAccount.FEE_REVENUE), eq(new BigDecimal("25.00")), eq(EntryType.PREPAYMENT_FEE), eq('C'), anyString(), eq(settlementId));
        verify(ledgerRepository).saveHouseEntry(eq(orionpay.merchant.domain.model.enums.HouseAccount.ANTICIPATION), eq(new BigDecimal("1000.00")), eq(EntryType.PREPAYMENT_CREDIT), eq('D'), anyString(), eq(settlementId));
    }

    @Test
    void shouldRejectAnticipation_WhenInstallmentIsNotScheduled() {
        // Given: só recebível futuro (SCHEDULED) pode ser antecipado (ADR 0001)
        AnticipationRequest request = new AnticipationRequest(List.of(settlementId));
        PricingEntity pricing = new PricingEntity();
        pricing.setAnticipationFee(new BigDecimal("2.5"));
        entry.setStatus(SettlementStatus.SETTLED);
        when(pricingRepository.findByMerchantId(merchantId)).thenReturn(List.of(pricing));
        when(settlementRepository.findByIdForUpdate(settlementId)).thenReturn(Optional.of(entry));

        // When / Then
        assertThrows(DomainException.class, () -> useCase.execute(merchantId, request));
        verify(ledgerRepository, never()).saveEntry(any(), any(), any(), any(), any(), any());
    }
}
