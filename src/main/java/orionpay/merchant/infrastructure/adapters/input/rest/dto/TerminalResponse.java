package orionpay.merchant.infrastructure.adapters.input.rest.dto;

import orionpay.merchant.domain.model.Terminal;

import java.util.UUID;

/** Terminal do lojista no portal. Não expõe o id do lojista (vem do token). */
public record TerminalResponse(UUID id, String serialNumber, String model, String status, String statusDescription) {

    public static TerminalResponse fromDomain(Terminal terminal) {
        return new TerminalResponse(
                terminal.getId(),
                terminal.getSerialNumber(),
                terminal.getModel(),
                terminal.getStatus() != null ? terminal.getStatus().name() : null,
                terminal.getStatus() != null ? terminal.getStatus().getDescription() : null);
    }
}
