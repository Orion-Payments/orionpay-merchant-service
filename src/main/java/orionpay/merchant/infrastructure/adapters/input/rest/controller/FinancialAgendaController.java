package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.domain.service.FinancialAgendaService;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.FinancialAgendaResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.SettlementDetailResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/merchants")
@RequiredArgsConstructor
public class FinancialAgendaController {

    private final FinancialAgendaService service;
    private final SecurityContextService securityContextService;

    @GetMapping("/{id}/agenda")
    public ResponseEntity<FinancialAgendaResponse> getAgenda(
            @PathVariable UUID id,
            @RequestParam int year,
            @RequestParam int month,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String status
    ) {
        securityContextService.assertCanAccessMerchant(id);
        FinancialAgendaResponse response = service.getAgenda(id, year, month, page, size, status);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/agenda/{settlementId}/detail")
    public ResponseEntity<SettlementDetailResponse> getSettlementDetail(
            @PathVariable UUID settlementId
    ) {
        // SEC-04: a liquidação é buscada já filtrada pelo lojista do token
        UUID merchantId = securityContextService.getCurrentMerchantId();
        SettlementDetailResponse response = service.getSettlementDetail(merchantId, settlementId);
        return ResponseEntity.ok(response);
    }
}
