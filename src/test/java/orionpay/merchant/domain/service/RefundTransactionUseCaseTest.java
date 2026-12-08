package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.Merchant;
import orionpay.merchant.domain.model.Refund;
import orionpay.merchant.domain.model.Transaction;
import orionpay.merchant.domain.model.TransactionSource;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.domain.model.enums.TransactionStatus;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.RefundAgendaRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.LedgerRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FIN-17: regras do estorno que não dependem do banco (o fluxo com Postgres está no teste de integração). */
@ExtendWith(MockitoExtension.class)
class RefundTransactionUseCaseTest {

    @Mock private LedgerRepository ledgerRepository;
    @Mock private AcquiringSwitchPort acquiringSwitch;
    @Mock private RefundAgendaRepository agenda;
    @Mock private RefundLedgerService refundLedgerService;

    @InjectMocks private RefundTransactionUseCase useCase;

    private UUID merchantId;
    private Transaction sale;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        sale = new Transaction();
        sale.setId(UUID.randomUUID());
        sale.setMerchant(Merchant.create(merchantId, "Loja", "12345678000199", "l@t.com"));
        sale.setAmount(new BigDecimal("150.00"));
        sale.setProductType(ProductType.CREDIT_A_VISTA);
        sale.setStatus(TransactionStatus.APPROVED);
        sale.setCreatedAt(LocalDateTime.now());
        sale.setNsu("004060");
        sale.setSource(new TransactionSource("POS-ATACADO-01", "v1", "CHIP"));
        when(refundLedgerService.loadSale(merchantId, sale.getId())).thenReturn(Optional.of(sale));
    }

    @Test
    void reversedSale_isRejectedWithoutCallingTheNetwork() {
        sale.setStatus(TransactionStatus.REVERSED);
        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request()));
        assertThat(ex.getCode()).isEqualTo("ALREADY_REVERSED");
        verify(acquiringSwitch, never()).refundTransaction(any());
    }

    @Test
    void declinedSale_cannotBeRefunded() {
        sale.setStatus(TransactionStatus.DECLINED);
        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request()));
        assertThat(ex.getCode()).isEqualTo("REFUND_NOT_ALLOWED");
        verify(acquiringSwitch, never()).refundTransaction(any());
    }

    @Test
    void saleOlderThan90Days_cannotBeRefunded() {
        sale.setCreatedAt(LocalDateTime.now().minusDays(91));
        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request()));
        assertThat(ex.getCode()).isEqualTo("REFUND_WINDOW_EXPIRED");
    }

    @Test
    void networkDecline_isReportedAndNothingIsWritten() {
        when(agenda.sentToClearing(sale.getId())).thenReturn(false);
        when(agenda.receivedFromSale(merchantId, sale.getId())).thenReturn(BigDecimal.ZERO);
        when(acquiringSwitch.refundTransaction(any())).thenReturn(Optional.of(
                Refund.Result.builder().responseCode("05").description("recusado").build()));

        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request()));

        assertThat(ex.getMessage()).contains("recusou o estorno (código 05)");
        verify(refundLedgerService, never()).apply(any(), any(), any(), any());
    }

    private RefundRequest request() {
        return new RefundRequest(sale.getId(), "Compra não reconhecida");
    }
}
