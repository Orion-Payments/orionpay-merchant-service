package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;
import orionpay.merchant.infrastructure.adapters.output.email.SendEmailReceiptUseCase;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transactions")
@RequiredArgsConstructor
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class TransactionEmailController {

    private final SendEmailReceiptUseCase sendEmailReceiptUseCase;
    private final SecurityContextService securityContextService;

    /**
     * Envia o comprovante de uma transação do lojista autenticado.
     * O lojista vem do token (SEC-05); transação de outro lojista responde 404.
     */
    @PostMapping("/{transactionId}/send-email")
    public ResponseEntity<Void> sendEmail(
            @PathVariable UUID transactionId,
            @Valid @RequestBody EmailRequest request) {

        UUID merchantId = securityContextService.getCurrentMerchantId();
        sendEmailReceiptUseCase.execute(transactionId, merchantId, request.email());
        return ResponseEntity.accepted().build();
    }

    public record EmailRequest(
            @NotBlank(message = "E-mail é obrigatório")
            @Email(message = "E-mail inválido")
            String email
    ) {}
}
