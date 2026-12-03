package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.application.ports.input.rest.dto.DashboardSummaryDto;
import orionpay.merchant.domain.service.GetDashboardSummaryUseCase;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaDailySummaryRepository;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class DashboardController {

    private final GetDashboardSummaryUseCase dashboardUseCase;
    private final JpaDailySummaryRepository dailySummaryRepository;
    private final SecurityContextService securityContextService;

    @GetMapping("/{merchantId}/summary")
    public ResponseEntity<DashboardSummaryDto> getSummary(
            @PathVariable UUID merchantId,
            @RequestParam(defaultValue = "hoje") String period) {

        securityContextService.assertCanAccessMerchant(merchantId);
        DashboardSummaryDto summary = dashboardUseCase.execute(merchantId, period);
        return ResponseEntity.ok(summary);
    }

    /**
     * ENDPOINT DE MANUTENÇÃO: reconstrói o resumo do dashboard a partir das transações reais.
     * Restrito a ROLE_ADMIN (SEC-03).
     */
    @PostMapping("/{merchantId}/rebuild-summary")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ResponseEntity<String> rebuild(@PathVariable UUID merchantId) {
        dailySummaryRepository.rebuildSummary(merchantId);
        return ResponseEntity.ok("Resumo reconstruído com sucesso para o lojista " + merchantId);
    }
}
