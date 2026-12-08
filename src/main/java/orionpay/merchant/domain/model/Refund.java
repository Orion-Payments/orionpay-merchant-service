package orionpay.merchant.domain.model;

import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;
import java.util.UUID;

/** Estorno de uma venda enviado ao switch (0400 na rede, FIN-17). */
public final class Refund {

    private Refund() {} // Utility class

    /**
     * Dados da venda original. Não leva o PAN (o merchant-service não guarda): a rede acha a venda pelo NSU (STAN),
     * terminal, valor e RRN.
     */
    @Value
    @Builder
    public static class Request {
        UUID originalTransactionId;
        UUID merchantId;
        String terminalSerialNumber;
        BigDecimal amount;
        String originalNsu;
        String originalRrn;
        String originalAuthorizationCode;
        String reason;
    }

    @Value
    @Builder
    public static class Result {
        String responseCode;   // "00" estornado; "25" venda não encontrada na rede; "91" sem resposta
        String description;
        String nsuAcquirer;    // STAN do estorno
        String refundId;       // id do estorno no switch

        public boolean approved() {
            return "00".equals(responseCode);
        }
    }
}
