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
        // SIM-01: o que a rede recebe na autorização (0100)
        String entryMode;                        // CONTACTLESS, CONTACTLESS_PIN, CHIP, CHIP_PIN, MAGSTRIPE, MANUAL
        @ToString.Exclude String cardExpiry;     // YYMM (DE 14)
        String productType;                      // DEBIT, CREDIT_A_VISTA, CREDIT_PARCELADO (DE 3)
        int installments;
        String mcc;                              // DB-19; nulo = MCC padrão da configuração (DE 18)
        String merchantDocument;                 // CNPJ: Card Acceptor ID (DE 42)
        String merchantName;                     // DE 43
        String merchantCity;                     // DE 43
        @ToString.Exclude String emvCryptogram;  // chip (DE 55): ARQC, tag 9F26
        @ToString.Exclude String emvAtc;         // tag 9F36
        @ToString.Exclude String emvIad;         // tag 9F10
        @ToString.Exclude String emvAip;         // tag 82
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