package orionpay.merchant.domain.service;

import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.application.ports.output.EventPublisherPort;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.ForbiddenException;
import orionpay.merchant.domain.excepion.TransactionDeclinedException;
import orionpay.merchant.domain.model.enums.TerminalStatus;
import orionpay.merchant.domain.model.*;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.MerchantRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.PricingRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TerminalRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TransactionRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

@Log4j2
@Service
@RequiredArgsConstructor
public class AuthorizeTransactionUseCase {

    private final MerchantRepository merchantRepository;
    private final TransactionRepository transactionRepository;
    private final AcquiringSwitchPort acquiringSwitch;
    private final PricingRepository pricingRepository;
    private final IdempotencyService idempotencyService;
    private final EventPublisherPort eventPublisher;
    private final TerminalRepository terminalRepository;
    private final MerchantAcceptanceService acceptanceService;

    /**
     * @param merchantId lojista autenticado, vindo do token (SEC-02). Nunca do corpo da requisição.
     */
    // FIN-03: a recusa grava a transação DECLINED e lança TransactionDeclinedException, que não desfaz
    // a gravação. Qualquer outra exceção desfaz tudo (venda aprovada sem evento no outbox não fica salva).
    @Transactional(noRollbackFor = TransactionDeclinedException.class)
    @CacheEvict(value = "dashboard_summary", allEntries = true)
    public TransactionResponse execute(UUID merchantId, TransactionRequest request, String idempotencyKey) {
        // SEC-02: o terminal precisa ser do lojista do token e estar ativo. Validado antes da trava de
        // idempotência para que uma recusa determinística não prenda a chave.
        validateTerminal(merchantId, request.terminalSn());
        // Gestão de Aceitação (portal): produto desligado pelo lojista não chega ao switch. Também antes da trava
        // de idempotência, pelo mesmo motivo do terminal.
        if (acceptanceService.isRefused(merchantId, request.productType())) {
            throw new DomainException("O lojista não aceita " + request.productType().getDescription()
                    + ": o produto está desligado na Gestão de Aceitação.", "PRODUCT_NOT_ACCEPTED");
        }

        IdempotencyResult cachedResult = idempotencyService.checkAndLock(idempotencyKey);
        if (cachedResult != null) {
            if ("SUCCESS".equals(cachedResult.getStatus())) {
                log.info("Requisição de autorização idempotente (já processada). Chave: {}", idempotencyKey);
                return (TransactionResponse) cachedResult.getResponseBody();
            } else {
                throw new DomainException(cachedResult.getErrorMessage(), "IDEMPOTENCY_ERROR");
            }
        }

        try {
            log.info("Iniciando autorização de transação para o merchantId: {} | Terminal: {} | Valor: {}",
                    merchantId, request.terminalSn(), request.amount());

            Merchant merchant = merchantRepository.findById(merchantId)
                    .orElseThrow(() -> new DomainException("Lojista não encontrado.", "MERCHANT_NOT_FOUND"));

            var pricing = pricingRepository.findCurrentPricing(merchant.getId(), request.productType())
                    .orElseThrow(() -> new DomainException("Lojista sem configuração de taxas para " + request.productType()));

            Transaction transaction = new Transaction(
                    UUID.randomUUID(),
                    merchant,
                    request.amount(),
                    request.productType(),
                    new TransactionSource(request.terminalSn(), "v1.0", request.entryMode())
            );

            transaction.setCardInfo(request.cardBrand(), request.cardBin(), request.cardLastFour(), request.cardHolderName());

            log.info("Enviando transação para o Switch gRPC. TransactionId: {}", transaction.getId());
            
            Authorization.Request authRequest = toAuthorizationRequest(transaction, request);
            Optional<Authorization.Result> authResultOpt = acquiringSwitch.authorizeTransaction(authRequest);

            if (authResultOpt.isEmpty()) {
                String errorMsg = "Falha de comunicação com o sistema autorizador.";
                transaction.decline(errorMsg);
                transactionRepository.save(transaction);
                idempotencyService.saveError(idempotencyKey, errorMsg);
                throw new TransactionDeclinedException(errorMsg, "COMMUNICATION_FAILURE");
            }

            Authorization.Result authResult = authResultOpt.get();
            boolean isApproved = "00".equals(authResult.getResponseCode());

            if (!isApproved) {
                String errorMsg = "Transação negada pelo autorizador. Código: " + authResult.getResponseCode();
                log.warn(errorMsg);
                transaction.decline(errorMsg);
                transactionRepository.save(transaction);
                idempotencyService.saveError(idempotencyKey, errorMsg);
                throw new TransactionDeclinedException(errorMsg, "TRANSACTION_DECLINED");
            }

            // DB-05: aprovação exige o NSU e o código de autorização reais devolvidos pelo switch.
            if (isBlank(authResult.getNsuAcquirer()) || isBlank(authResult.getAuthorizationCode())) {
                String errorMsg = "Autorização sem NSU ou código de autorização. Venda recusada.";
                log.error("{} Transação {} | Id no switch: {} | Código de resposta: {}. Conciliar com o switch.",
                        errorMsg, transaction.getId(), authResult.getId(), authResult.getResponseCode());
                transaction.decline(errorMsg);
                transactionRepository.save(transaction);
                idempotencyService.saveError(idempotencyKey, errorMsg);
                throw new TransactionDeclinedException(errorMsg, "AUTHORIZATION_DATA_MISSING");
            }

            transaction.calculateNetValue(pricing.getMdrPercentage());
            // FIN-12: o RRN (nsu_brand do switch) é a chave da conciliação com a liquidação da bandeira (ADR 0004)
            transaction.processApproval(authResult.getNsuAcquirer(), authResult.getAuthorizationCode(), authResult.getNsuBrand());

            transactionRepository.save(transaction);
            log.info("Transação autorizada e persistida com sucesso. ID: {} | NSU: {}", transaction.getId(), transaction.getNsu());

            TransactionEvent event = TransactionEvent.builder()
                    .id(UUID.randomUUID())
                    .transactionId(transaction.getId())
                    .merchantId(merchant.getId())
                    .amount(transaction.getAmount())
                    .productType(transaction.getProductType())
                    .installments(request.installments())
                    .status(transaction.getStatus())
                    .occurredAt(LocalDateTime.now())
                    .description("Transação autorizada via Outbox")
                    .build();

            eventPublisher.publish(event);

            TransactionResponse response = TransactionResponse.fromDomain(transaction, "Transação aprovada.");
            idempotencyService.saveSuccess(idempotencyKey, response);
            return response;

        } catch (Exception e) {
            log.error("Erro inesperado ao autorizar transação para merchantId: {}", merchantId, e);
            if (!(e instanceof DomainException)) {
                idempotencyService.releaseLock(idempotencyKey);
            }
            throw e;
        }
    }

    private void validateTerminal(UUID merchantId, String terminalSn) {
        Terminal terminal = terminalRepository.findBySerialNumber(terminalSn)
                .filter(t -> merchantId.equals(t.getMerchantId()))
                // Inexistente ou de outro lojista: mesma resposta, sem revelar a quem pertence.
                .orElseThrow(() -> new ForbiddenException("Terminal não autorizado para este lojista."));
        if (terminal.getStatus() != TerminalStatus.ACTIVE) {
            throw new DomainException("Terminal " + terminalSn + " inativo.", "TERMINAL_INACTIVE");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private Authorization.Request toAuthorizationRequest(Transaction transaction, TransactionRequest request) {
        // long amountInCents = request.amount().multiply(new BigDecimal("100")).longValue(); // Removido
        String panMasked = request.cardBin() + "******" + request.cardLastFour();

        // Garante que pinBlock nunca seja nulo
        String pinBlock = request.pinBlock() != null ? request.pinBlock() : "";

        var merchant = transaction.getMerchant();
        return Authorization.Request.builder()
                .id(transaction.getId())
                .merchantId(merchant.getId())
                .terminalId(request.terminalSn())
                .amount(request.amount()) // Usando BigDecimal amount diretamente
                .pinBlock(pinBlock)
                .panMasked(panMasked)
                .pan(request.cardNumber())
                .cardHolderName(request.cardHolderName())
                // SIM-01: o que a rede recebe na autorização (0100)
                .entryMode(request.entryMode())
                .cardExpiry(request.expirationDate())
                .productType(request.productType() == null ? null : request.productType().name())
                .installments(request.installments() == null ? 1 : request.installments())
                .mcc(merchant.getMcc())
                .merchantDocument(merchant.getDocument())
                .merchantName(merchant.getLegalName())
                .merchantCity(merchant.getBusinessAddress() == null ? null : merchant.getBusinessAddress().city())
                .emvCryptogram(request.applicationCryptogram())
                .emvAtc(request.atc())
                .emvIad(request.issuerApplicationData())
                .emvAip(request.aip())
                .build();
    }
}