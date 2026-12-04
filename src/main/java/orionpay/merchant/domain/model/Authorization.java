package orionpay.merchant.domain.model;

import lombok.Builder;
import lombok.ToString;
import lombok.Value;

import java.math.BigDecimal; // Importar BigDecimal
import java.time.Instant;
import java.util.UUID;

public final class Authorization {

    private Authorization() {} // Utility class

    @Value
    @Builder
    public static class Request {
        UUID id;
        UUID merchantId;
        String terminalId;
        BigDecimal amount; // Alterado de long amountInCents para BigDecimal amount
        int currencyCode;
        @ToString.Exclude String pinBlock;      // SEC-06: nunca no toString (log)
        String panMasked;
        @ToString.Exclude String pan;           // SEC-06: PAN completo só vai no gRPC (canal com TLS)
        @ToString.Exclude String cardHolderName;
    }

    @Value
    @Builder
    public static class Result {
        UUID id;
        String responseCode;
        String nsuAcquirer;
        String nsuBrand;
        String authorizationCode;
        Instant authorizedAt;
    }
}