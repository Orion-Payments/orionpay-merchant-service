package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.domain.service.ListMerchantTerminalsUseCase;
import orionpay.merchant.domain.service.ManageMerchantTerminalsUseCase;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RegisterTerminalRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TerminalResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;

import java.util.List;
import java.util.UUID;

/**
 * Terminais do lojista autenticado. O lojista vem do token: qualquer {@code merchantId} enviado pelo cliente é
 * ignorado. Regras de cadastro e bloqueio em {@link ManageMerchantTerminalsUseCase}.
 */
@RestController
@RequestMapping("/api/v1/terminals")
@RequiredArgsConstructor
public class TerminalController {

    private final ListMerchantTerminalsUseCase listMerchantTerminalsUseCase;
    private final ManageMerchantTerminalsUseCase manageMerchantTerminalsUseCase;
    private final SecurityContextService securityContextService;

    @GetMapping
    public ResponseEntity<List<TerminalResponse>> list() {
        var merchantId = securityContextService.getCurrentMerchantId();
        return ResponseEntity.ok(listMerchantTerminalsUseCase.execute(merchantId).stream()
                .map(TerminalResponse::fromDomain)
                .toList());
    }

    @PostMapping
    public ResponseEntity<TerminalResponse> register(@Valid @RequestBody RegisterTerminalRequest request) {
        var merchantId = securityContextService.getCurrentMerchantId();
        var terminal = manageMerchantTerminalsUseCase.register(merchantId, request.serialNumber(), request.model());
        return ResponseEntity.status(HttpStatus.CREATED).body(TerminalResponse.fromDomain(terminal));
    }

    @PatchMapping("/{terminalId}/toggle-status")
    public ResponseEntity<TerminalResponse> toggleStatus(@PathVariable UUID terminalId) {
        var merchantId = securityContextService.getCurrentMerchantId();
        return ResponseEntity.ok(TerminalResponse.fromDomain(manageMerchantTerminalsUseCase.toggleStatus(merchantId, terminalId)));
    }
}
