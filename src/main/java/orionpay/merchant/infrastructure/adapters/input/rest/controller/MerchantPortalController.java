package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import orionpay.merchant.domain.service.MerchantAcceptanceService;
import orionpay.merchant.domain.service.MerchantPortalQueryService;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.ConfigsResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.MerchantProfileResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.PricingResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.MerchantPortalDtos.UpdateConfigsRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;

import java.util.List;
import java.util.UUID;

/**
 * Perfil, taxas e Gestão de Aceitação do lojista no portal. O {@code {id}} da URL precisa ser o lojista do token
 * (403 caso contrário, SEC-03).
 */
@RestController
@RequestMapping("/api/v1/merchants")
@RequiredArgsConstructor
public class MerchantPortalController {

    private final MerchantPortalQueryService queryService;
    private final MerchantAcceptanceService acceptanceService;
    private final SecurityContextService securityContextService;

    @GetMapping("/{id}")
    public ResponseEntity<MerchantProfileResponse> profile(@PathVariable UUID id) {
        securityContextService.assertCanAccessMerchant(id);
        return ResponseEntity.ok(queryService.profile(id));
    }

    @GetMapping("/{id}/pricing")
    public ResponseEntity<List<PricingResponse>> pricing(@PathVariable UUID id) {
        securityContextService.assertCanAccessMerchant(id);
        return ResponseEntity.ok(queryService.pricing(id));
    }

    @GetMapping("/{id}/configs")
    public ResponseEntity<ConfigsResponse> configs(@PathVariable UUID id) {
        securityContextService.assertCanAccessMerchant(id);
        return ResponseEntity.ok(new ConfigsResponse(queryService.acceptance(id)));
    }

    /** Liga/desliga produtos. Produto desligado é recusado na autorização antes de chegar ao switch. */
    @PatchMapping("/{id}/configs")
    public ResponseEntity<ConfigsResponse> updateConfigs(@PathVariable UUID id, @Valid @RequestBody UpdateConfigsRequest request) {
        securityContextService.assertCanAccessMerchant(id);
        acceptanceService.update(id, request.acceptance().stream()
                .map(a -> new MerchantAcceptanceService.ProductAcceptance(a.productType(), a.accepted()))
                .toList());
        return ResponseEntity.ok(new ConfigsResponse(queryService.acceptance(id)));
    }
}
