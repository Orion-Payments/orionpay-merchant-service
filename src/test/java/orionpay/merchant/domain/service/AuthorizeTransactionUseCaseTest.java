package orionpay.merchant.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.application.ports.output.EventPublisherPort;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TerminalRepository;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.domain.excepion.ForbiddenException;
import orionpay.merchant.domain.model.*;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.MerchantRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.PricingRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TransactionRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthorizeTransactionUseCaseTest {

    @Mock
    private MerchantRepository merchantRepository;
    @Mock
    private TransactionRepository transactionRepository;
    @Mock
    private AcquiringSwitchPort acquiringSwitch;
    @Mock
    private PricingRepository pricingRepository;
    @Mock
    private IdempotencyService idempotencyService;
    @Mock
    private EventPublisherPort eventPublisher;
    @Mock
    private TerminalRepository terminalRepository;
    @Mock
    private MerchantAcceptanceService acceptanceService; // sem stub: isRefused = false (produto aceito)

    @InjectMocks
    private AuthorizeTransactionUseCase useCase;

    private UUID merchantId;
    private String idempotencyKey;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        idempotencyKey = UUID.randomUUID().toString();
    }

    @Test
    void shouldAuthorizeTransaction_WhenAllValidationsPass() {
        // Arrange
        TransactionRequest request = new TransactionRequest(
                BigDecimal.valueOf(100.00), 
                ProductType.CREDIT_A_VISTA, 
                1, 
                "TERM1",
                "REF123", // externalReference
                "EMV",    // entryMode
                "VISA",   // cardBrand
                "JOHN DOE",// cardHolderName
                "1234567812345678", // cardNumber
                "12/29", // expirationDate
                "123",   // cvv
                "123456", // applicationCryptogram
                "1234",  // atc
                "0123456789ABCDEF" // pinBlock (16 hex)
        );

        Merchant merchant = Merchant.create(merchantId, "Empresa Teste", "12345678000199", "teste@empresa.com");
        
        MerchantPricing pricing = new MerchantPricing();
        pricing.setMdrPercentage(BigDecimal.valueOf(2.5));

        Authorization.Result authResult = Authorization.Result.builder()
                .responseCode("00")
                .nsuAcquirer("123")
                .nsuBrand("456")
                .authorizationCode("A1B2C3")
                .build();

        when(terminalRepository.findBySerialNumber("TERM1")).thenReturn(Optional.of(activeTerminal("TERM1")));
        when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(pricingRepository.findCurrentPricing(merchantId, ProductType.CREDIT_A_VISTA)).thenReturn(Optional.of(pricing));
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.of(authResult));

        // Act
        TransactionResponse response = useCase.execute(merchantId, request, idempotencyKey);

        // Assert
        assertThat(response).isNotNull();
        assertThat(response.status().toString()).isEqualTo("APPROVED");

        verify(transactionRepository, times(1)).save(any(Transaction.class));
        verify(eventPublisher, times(1)).publish(any(TransactionEvent.class));
        verify(idempotencyService, times(1)).saveSuccess(eq(idempotencyKey), any(TransactionResponse.class));
    }

    /** SIM-01 / DB-19: a autorização (0100) leva à rede o modo de entrada, a validade, o chip e o estabelecimento. */
    @Test
    void autorizacaoLevaARedeOsDadosDoCartaoDoChipEDoEstabelecimento() {
        TransactionRequest request = new TransactionRequest(
                BigDecimal.valueOf(100.00), ProductType.DEBIT, 1, "TERM1", "REF123", "CONTACTLESS_PIN", "VISA",
                "JOHN DOE", "1234567812345678", "2912", null, "A1B2C3D4E5F60718", "0042",
                "0123456789ABCDEF", "06010A03A00000", "3900");
        Merchant merchant = Merchant.create(merchantId, "Atacado Orion LTDA", "12345678000195", "a@orion.com");
        merchant.setMcc("5411");
        merchant.changeAddress(new orionpay.merchant.domain.model.Address(
                "Rua A", "1", null, "Centro", "São Paulo", "SP", "01310100"));
        MerchantPricing pricing = new MerchantPricing();
        pricing.setMdrPercentage(BigDecimal.valueOf(1.5));

        when(terminalRepository.findBySerialNumber("TERM1")).thenReturn(Optional.of(activeTerminal("TERM1")));
        when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(pricingRepository.findCurrentPricing(merchantId, ProductType.DEBIT)).thenReturn(Optional.of(pricing));
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.of(
                Authorization.Result.builder().responseCode("00").nsuAcquirer("1").authorizationCode("A1").build()));

        useCase.execute(merchantId, request, idempotencyKey);

        var captor = org.mockito.ArgumentCaptor.forClass(Authorization.Request.class);
        verify(acquiringSwitch).authorizeTransaction(captor.capture());
        Authorization.Request sent = captor.getValue();
        assertThat(sent.getEntryMode()).isEqualTo("CONTACTLESS_PIN");
        assertThat(sent.getCardExpiry()).isEqualTo("2912");
        assertThat(sent.getProductType()).isEqualTo("DEBIT");
        assertThat(sent.getMcc()).isEqualTo("5411");
        assertThat(sent.getMerchantDocument()).isEqualTo("12345678000195");
        assertThat(sent.getMerchantName()).isEqualTo("Atacado Orion LTDA");
        assertThat(sent.getMerchantCity()).isEqualTo("São Paulo");
        assertThat(sent.getEmvCryptogram()).isEqualTo("A1B2C3D4E5F60718");
        assertThat(sent.getEmvAtc()).isEqualTo("0042");
        assertThat(sent.getEmvIad()).isEqualTo("06010A03A00000");
        assertThat(sent.getEmvAip()).isEqualTo("3900");
    }

    @Test
    void mccDoLojistaTemQuatroDigitos() {
        Merchant merchant = Merchant.create(merchantId, "Loja", "12345678000195", "a@b.com");
        merchant.setMcc("5411");
        assertThat(merchant.getMcc()).isEqualTo("5411");
        merchant.setMcc(null); // lojista antigo: usa o padrão
        assertThat(merchant.getMcc()).isNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> merchant.setMcc("54A1"))
                .isInstanceOf(orionpay.merchant.domain.excepion.DomainException.class);
    }

    @Test
    void shouldThrowDomainException_WhenMerchantNotFound() {
        // Arrange
        TransactionRequest request = new TransactionRequest(
                BigDecimal.valueOf(100.00), 
                ProductType.CREDIT_A_VISTA, 
                1, 
                "TERM1",
                "REF123", 
                "EMV", 
                "VISA", 
                "JOHN DOE", 
                "1234567812345678", 
                "12/29", 
                "123", 
                "123456", 
                "1234", 
                "0123456789ABCDEF"
        );

        when(terminalRepository.findBySerialNumber("TERM1")).thenReturn(Optional.of(activeTerminal("TERM1")));
        when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.empty());

        // Act & Assert
        DomainException exception = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));
        assertThat(exception.getMessage()).isEqualTo("Lojista não encontrado.");

        verify(acquiringSwitch, never()).authorizeTransaction(any());
    }

    // ---------------------------------------------------------------- SEC-02: terminal precisa ser do lojista do token

    @Test
    void shouldRejectAuthorization_WhenTerminalBelongsToAnotherMerchant() {
        // Given: o terminal informado é de outro lojista
        TransactionRequest request = requestWithTerminal("SN-DE-B");
        Terminal terminalOfB = new Terminal(UUID.randomUUID(), "SN-DE-B", "POS", UUID.randomUUID());
        terminalOfB.activate();
        lenient().when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        lenient().when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(
                Merchant.create(merchantId, "Empresa Teste", "12345678000199", "teste@empresa.com")));
        lenient().when(terminalRepository.findBySerialNumber("SN-DE-B")).thenReturn(Optional.of(terminalOfB));

        // When / Then: recusado antes de falar com o switch
        assertThrows(ForbiddenException.class, () -> useCase.execute(merchantId, request, idempotencyKey));
        verify(acquiringSwitch, never()).authorizeTransaction(any());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void shouldRejectAuthorization_WhenTerminalIsNotRegistered() {
        // Given
        TransactionRequest request = requestWithTerminal("SN-INEXISTENTE");
        lenient().when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        lenient().when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(
                Merchant.create(merchantId, "Empresa Teste", "12345678000199", "teste@empresa.com")));
        lenient().when(terminalRepository.findBySerialNumber("SN-INEXISTENTE")).thenReturn(Optional.empty());

        // When / Then
        assertThrows(ForbiddenException.class, () -> useCase.execute(merchantId, request, idempotencyKey));
        verify(acquiringSwitch, never()).authorizeTransaction(any());
    }

    @Test
    void shouldRejectAuthorization_WhenTerminalIsNotActive() {
        // Given: terminal do próprio lojista, mas inativo
        TransactionRequest request = requestWithTerminal("SN-A");
        Terminal inactive = new Terminal(UUID.randomUUID(), "SN-A", "POS", merchantId); // nasce INACTIVE
        lenient().when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        lenient().when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(
                Merchant.create(merchantId, "Empresa Teste", "12345678000199", "teste@empresa.com")));
        lenient().when(terminalRepository.findBySerialNumber("SN-A")).thenReturn(Optional.of(inactive));

        // When / Then
        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));
        assertThat(ex.getMessage()).contains("inativo");
        verify(acquiringSwitch, never()).authorizeTransaction(any());
    }

    // ---------------------------------------------------------------- Gestão de Aceitação (portal)

    @Test
    void shouldRejectSale_WhenMerchantTurnedTheProductOff() {
        // Given: terminal válido, mas o lojista desligou o crédito à vista no portal
        TransactionRequest request = requestWithTerminal("TERM1");
        when(terminalRepository.findBySerialNumber("TERM1")).thenReturn(Optional.of(activeTerminal("TERM1")));
        when(acceptanceService.isRefused(merchantId, ProductType.CREDIT_A_VISTA)).thenReturn(true);

        // When
        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        // Then: recusada antes do switch e sem prender a chave de idempotência
        assertThat(ex.getCode()).isEqualTo("PRODUCT_NOT_ACCEPTED");
        verify(acquiringSwitch, never()).authorizeTransaction(any());
        verify(idempotencyService, never()).checkAndLock(anyString());
    }

    // ---------------------------------------------------------------- DB-05: NSU real obrigatório

    @Test
    void shouldDeclineSale_WhenSwitchApprovesWithoutNsu() {
        // Given: o switch aprova ("00") mas não devolve NSU nem código de autorização
        TransactionRequest request = requestWithTerminal("TERM1");
        MerchantPricing pricing = new MerchantPricing();
        pricing.setMdrPercentage(BigDecimal.valueOf(2.5));
        when(terminalRepository.findBySerialNumber("TERM1")).thenReturn(Optional.of(activeTerminal("TERM1")));
        when(idempotencyService.checkAndLock(idempotencyKey)).thenReturn(null);
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(
                Merchant.create(merchantId, "Empresa Teste", "12345678000199", "teste@empresa.com")));
        when(pricingRepository.findCurrentPricing(merchantId, ProductType.CREDIT_A_VISTA)).thenReturn(Optional.of(pricing));
        when(acquiringSwitch.authorizeTransaction(any(Authorization.Request.class))).thenReturn(Optional.of(
                Authorization.Result.builder().id(UUID.randomUUID()).responseCode("00").build()));

        // When
        DomainException ex = assertThrows(DomainException.class, () -> useCase.execute(merchantId, request, idempotencyKey));

        // Then: recusada; nada de evento de venda aprovada; NSU nunca é o código de resposta
        assertThat(ex.getMessage()).contains("NSU");
        verify(eventPublisher, never()).publish(any());
        verify(idempotencyService).saveError(eq(idempotencyKey), anyString());
    }

    private Terminal activeTerminal(String serial) {
        Terminal terminal = new Terminal(UUID.randomUUID(), serial, "POS", merchantId);
        terminal.activate();
        return terminal;
    }

    private TransactionRequest requestWithTerminal(String terminalSn) {
        return new TransactionRequest(
                BigDecimal.valueOf(100.00), ProductType.CREDIT_A_VISTA, 1, terminalSn,
                "REF123", "EMV", "VISA", "JOHN DOE", "1234567812345678", "12/29", "123", "123456", "1234", "0123456789ABCDEF");
    }
}
