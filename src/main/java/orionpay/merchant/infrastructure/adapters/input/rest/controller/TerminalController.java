package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import orionpay.merchant.domain.service.ListMerchantTerminalsUseCase;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TerminalResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;

import java.util.List;

/**
 * Terminais do lojista autenticado. O lojista vem do token: qualquer {@code merchantId} enviado pelo cliente é
 * ignorado. Cadastro e bloqueio de terminal ainda não existem por aqui (dependem de como o terminal é provisionado).
 */
@RestController
@RequestMapping("/api/v1/terminals")
@RequiredArgsConstructor
public class TerminalController {

    private final ListMerchantTerminalsUseCase listMerchantTerminalsUseCase;
    private final SecurityContextService securityContextService;

    @GetMapping
    public ResponseEntity<List<TerminalResponse>> list() {
        var merchantId = securityContextService.getCurrentMerchantId();
        return ResponseEntity.ok(listMerchantTerminalsUseCase.execute(merchantId).stream()
                .map(TerminalResponse::fromDomain)
                .toList());
    }
}
