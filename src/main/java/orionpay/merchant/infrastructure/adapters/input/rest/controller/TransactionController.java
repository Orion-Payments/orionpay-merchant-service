package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.config.AuthenticatedUser;
import orionpay.merchant.domain.service.AuthorizeTransactionUseCase;
import orionpay.merchant.domain.service.GetTransactionDetailUseCase;
import orionpay.merchant.domain.service.GetTransactionExtratoUseCase;
import orionpay.merchant.domain.service.RefundTransactionUseCase;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionDetailResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionExtratoResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transactions")
@RequiredArgsConstructor
public class TransactionController {

    private final AuthorizeTransactionUseCase authorizeUseCase;
    private final GetTransactionExtratoUseCase getExtratoUseCase;
    private final GetTransactionDetailUseCase getDetailUseCase;
    private final RefundTransactionUseCase refundUseCase;
    private final SecurityContextService securityContextService;

    @PostMapping("/authorize")
    public ResponseEntity<TransactionResponse> authorize(
            @Valid @RequestBody TransactionRequest request,
            @RequestHeader("X-Idempotency-Key") String idempotencyKey
    ) {
        // SEC-02: o lojista vem do token; o terminal informado precisa ser dele (validado no caso de uso).
        UUID merchantId = securityContextService.getCurrentMerchantId();
        TransactionResponse response = authorizeUseCase.execute(merchantId, request, idempotencyKey);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/extrato")
    public ResponseEntity<Page<TransactionExtratoResponse>> getExtrato(
            @PageableDefault(size = 10) Pageable pageable
    ) {
        UUID merchantId = securityContextService.getCurrentMerchantId();
        Page<TransactionExtratoResponse> extrato = getExtratoUseCase.execute(merchantId, pageable);
        return ResponseEntity.ok(extrato);
    }

    /**
     * Detalhe de uma venda do lojista (portal: gaveta de detalhe e comprovante). Venda de outro lojista responde 404,
     * como se não existisse.
     */
    @GetMapping("/{transactionId}/detail")
    public ResponseEntity<TransactionDetailResponse> getDetail(@PathVariable UUID transactionId) {
        UUID merchantId = securityContextService.getCurrentMerchantId();
        return ResponseEntity.ok(TransactionDetailResponse.from(getDetailUseCase.execute(transactionId, merchantId)));
    }

    @PostMapping("/refund")
    public ResponseEntity<RefundResponse> requestRefund(
            @Valid @RequestBody RefundRequest request
    ) {
        // FIN-17: o estorno vai à rede (0400); só com o "00" dela a venda vira REVERSED e a agenda é ajustada
        UUID merchantId = securityContextService.getCurrentMerchantId();
        return ResponseEntity.ok(refundUseCase.execute(merchantId, request));
    }
}
