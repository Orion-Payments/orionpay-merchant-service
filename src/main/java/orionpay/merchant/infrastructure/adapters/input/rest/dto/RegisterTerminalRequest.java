package orionpay.merchant.infrastructure.adapters.input.rest.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Cadastro de terminal pelo lojista. O dono vem do token; não há campo de lojista. */
public record RegisterTerminalRequest(
        @NotBlank @Size(max = 50) String serialNumber,
        @Size(max = 100) String model
) {}
