package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.application.ports.input.rest.dto.DashboardSummaryDto;
import orionpay.merchant.domain.service.GetDashboardSummaryUseCase;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class DashboardController {

    private final GetDashboardSummaryUseCase dashboardUseCase;
    private final SecurityContextService securityContextService;

    @GetMapping("/{merchantId}/summary")
    public ResponseEntity<DashboardSummaryDto> getSummary(
            @PathVariable UUID merchantId,
            @RequestParam(defaultValue = "hoje") String period) {

        securityContextService.assertCanAccessMerchant(merchantId);
        DashboardSummaryDto summary = dashboardUseCase.execute(merchantId, period);
        return ResponseEntity.ok(summary);
    }
}
