package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import orionpay.merchant.application.ports.output.PaymentServicePort;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.IdempotencyException;
import orionpay.merchant.domain.excepion.InsufficientFundsException;
import orionpay.merchant.domain.excepion.PayoutPendingException;
import orionpay.merchant.domain.model.IdempotencyResult;
import orionpay.merchant.domain.model.PixEndToEndIdGenerator;
import orionpay.merchant.domain.service.withdraw.WithdrawalLedgerService;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.WithdrawRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PayoutEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPayoutRepository;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Orquestração do saque. A persistência (transações, saldo, estorno) é testada com Postgres real em
 * WithdrawMoneyUseCaseIntegrationTest (FIN-01, FIN-02).
 */
@ExtendWith(MockitoExtension.class)
class WithdrawMoneyUseCaseTest {

    private static final String E2E = "E12345678202612042107AbCdEf12345";

    @Mock private JpaPayoutRepository payoutRepository;
    @Mock private PaymentServicePort paymentService;
    @Mock private IdempotencyService idempotencyService;
    @Mock private PixEndToEndIdGenerator endToEndIdGenerator;
    @Mock private WithdrawalLedgerService ledgerService;

    @InjectMocks
    private WithdrawMoneyUseCase useCase;

    private final UUID merchantId = UUID.randomUUID();
    private final String idempotencyKey = "key-123";
    private final WithdrawRequest request = new WithdrawRequest(new BigDecimal("100.00"), "pix-key-123");
    private PayoutEntity payout;

    @BeforeEach
    void setUp() {
        payout = new PayoutEntity();
        payout.setId(UUID.randomUUID());
        payout.setMerchantId(merchantId);
        payout.setAmount(request.amount());
        payout.setExternalReference(E2E);
    }

    private void freshWithdrawal() {
        when(payoutRepository.existsByMerchantIdAndStatusIn(eq(merchantId), any())).thenReturn(false);
        when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        when(endToEndIdGenerator.generate()).thenReturn(E2E);
    }

    @Test
    void success_reservesForTokenMerchant_thenPaysPixWithSameEndToEndId_thenConfirms() {
        freshWithdrawal();
        when(ledgerService.reserve(merchantId, request.amount(), "pix-key-123", E2E)).thenReturn(payout);
        when(paymentService.processPixPayout("pix-key-123", request.amount(), E2E)).thenReturn(true);

        useCase.execute(merchantId, request, idempotencyKey);

        // FIN-09: id gravado na reserva antes do PIX, e o mesmo id vai ao PIX. SEC-01: só o lojista do token.
        InOrder order = inOrder(ledgerService, paymentService);
        order.verify(ledgerService).reserve(merchantId, request.amount(), "pix-key-123", E2E);
        order.verify(paymentService).processPixPayout("pix-key-123", request.amount(), E2E);
        order.verify(ledgerService).confirm(payout.getId());
        verify(idempotencyService).saveSuccess(eq(idempotencyKey), anyString());
        verify(ledgerService, never()).fail(any());
    }

    @Test
    void idempotencyKeyAlreadyFailed_throwsWithoutReserving() {
        when(payoutRepository.existsByMerchantIdAndStatusIn(eq(merchantId), any())).thenReturn(false);
        when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(new IdempotencyResult("ERROR", null, "Previous error"));

        IdempotencyException ex = assertThrows(IdempotencyException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        assertEquals("Previous error", ex.getMessage());
        verifyNoInteractions(ledgerService, paymentService);
    }

    @Test
    void activeWithdrawal_throwsWithoutReserving() {
        when(payoutRepository.existsByMerchantIdAndStatusIn(eq(merchantId), any())).thenReturn(true);

        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        assertEquals("ACTIVE_WITHDRAWAL", ex.getCode());
        verifyNoInteractions(ledgerService, paymentService);
    }

    @Test
    void insufficientFunds_savesErrorAndDoesNotCallPix() {
        freshWithdrawal();
        when(ledgerService.reserve(any(), any(), any(), any())).thenThrow(new InsufficientFundsException("Saldo insuficiente"));

        assertThrows(InsufficientFundsException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        verify(idempotencyService).saveError(eq(idempotencyKey), anyString());
        verifyNoInteractions(paymentService);
    }

    @Test
    void bankRejects_reversesOnceAndThrows() {
        freshWithdrawal();
        when(ledgerService.reserve(any(), any(), any(), any())).thenReturn(payout);
        when(paymentService.processPixPayout(any(), any(), any())).thenReturn(false);
        when(ledgerService.fail(payout.getId())).thenReturn(true);

        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        assertEquals("PAYOUT_REJECTED", ex.getCode());
        verify(ledgerService, times(1)).fail(payout.getId());
        verify(ledgerService, never()).confirm(any());
        verify(idempotencyService, atLeastOnce()).saveError(eq(idempotencyKey), eq("O banco recusou o pagamento."));
    }

    @Test
    void bankTimeout_marksWaitingAndDoesNotReverse() {
        freshWithdrawal();
        when(ledgerService.reserve(any(), any(), any(), any())).thenReturn(payout);
        when(paymentService.processPixPayout(any(), any(), any()))
                .thenThrow(new RuntimeException(new SocketTimeoutException("Read timed out")));

        assertThrows(PayoutPendingException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        verify(ledgerService).markWaitingBankConfirmation(payout.getId());
        verify(ledgerService, never()).fail(any());
    }

    @Test
    void unexpectedErrorAfterReserve_reversesAndThrows() {
        freshWithdrawal();
        when(ledgerService.reserve(any(), any(), any(), any())).thenReturn(payout);
        when(paymentService.processPixPayout(any(), any(), any())).thenThrow(new IllegalStateException("gateway caiu"));

        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        assertEquals("PAYOUT_ERROR", ex.getCode());
        verify(ledgerService).fail(payout.getId());
    }
}
