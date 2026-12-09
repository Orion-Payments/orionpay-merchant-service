package orionpay.merchant.infrastructure.adapters.input.rest.dto;

import jakarta.validation.constraints.*;
import org.hibernate.validator.constraints.CreditCardNumber;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.infrastructure.adapters.input.rest.validation.ValidTransactionRequest;

import java.math.BigDecimal;

/**
 * Pedido de autorização. Não tem {@code merchantId}: o lojista vem sempre do token (SEC-02).
 * Um {@code merchantId} enviado no JSON é ignorado.
 */
@ValidTransactionRequest
public record TransactionRequest(
        @NotNull(message = "Valor da transação é obrigatório")
        @DecimalMin(value = "0.01", message = "O valor mínimo da transação é 0.01")
        @Digits(integer = 12, fraction = 2, message = "Formato de valor inválido")
        BigDecimal amount,

        @NotNull(message = "Tipo de produto é obrigatório")
        ProductType productType,

        @Min(value = 1, message = "Mínimo de 1 parcela")
        @Max(value = 12, message = "Máximo de 12 parcelas")
        Integer installments,

        @NotBlank(message = "Serial do terminal é obrigatório")
        String terminalSn,

        String externalReference,

        @NotBlank(message = "Modo de entrada é obrigatório")
        String entryMode,

        @NotBlank(message = "A bandeira do cartão é obrigatória")
        String cardBrand,

        @NotBlank(message = "O nome do titular é obrigatório")
        String cardHolderName,

        @NotBlank(message = "O número do cartão é obrigatório")
        @CreditCardNumber(message = "Número de cartão inválido")
        String cardNumber,

        @NotBlank(message = "A data de expiração é obrigatória")
        String expirationDate,

        String cvv,
        String applicationCryptogram,
        String atc,
        
        //@NotBlank(message = "O PIN Block é obrigatório")
        @Size(min = 16, max = 16, message = "O PIN Block deve ter exatamente 16 caracteres (formato Hex).") // <-- Validação de tamanho
        @Pattern(regexp = "^[0-9A-Fa-f]{16}$", message = "O PIN Block deve ser um valor hexadecimal de 16 caracteres.") // <-- Validação de formato Hex
        String pinBlock,

        // Chip (EMV), lidos pelo terminal: vão no DE 55 da autorização junto com o criptograma e o ATC (SIM-01)
        @Pattern(regexp = "^[0-9A-Fa-f]{0,64}$", message = "issuerApplicationData deve ser hexadecimal")
        String issuerApplicationData,
        @Pattern(regexp = "^[0-9A-Fa-f]{0,4}$", message = "aip deve ser hexadecimal (2 bytes)")
        String aip
) {
        /** Pedido sem os dados extras do chip (formato anterior ao SIM-01). */
        public TransactionRequest(BigDecimal amount, ProductType productType, Integer installments, String terminalSn,
                                  String externalReference, String entryMode, String cardBrand, String cardHolderName,
                                  String cardNumber, String expirationDate, String cvv, String applicationCryptogram,
                                  String atc, String pinBlock) {
                this(amount, productType, installments, terminalSn, externalReference, entryMode, cardBrand,
                        cardHolderName, cardNumber, expirationDate, cvv, applicationCryptogram, atc, pinBlock, null, null);
        }

        /** SEC-06: o toString padrão do record imprimiria PAN, CVV e PIN block em log e em mensagem de exceção. */
        @Override
        public String toString() {
                return "TransactionRequest[amount=" + amount + ", productType=" + productType + ", installments=" + installments
                        + ", terminalSn=" + terminalSn + ", entryMode=" + entryMode + ", cardBrand=" + cardBrand
                        + ", card=" + maskPan(cardNumber) + ", cvv=" + (cvv == null ? "null" : "***")
                        + ", pinBlock=" + (pinBlock == null ? "null" : "***") + "]";
        }

        private static String maskPan(String pan) {
                if (pan == null || pan.length() < 10) return pan == null ? "null" : "***";
                return pan.substring(0, 6) + "*".repeat(pan.length() - 10) + pan.substring(pan.length() - 4);
        }

        public String cardBin() {
                if (cardNumber == null || cardNumber.length() < 6) return null;
                return cardNumber.substring(0, 6);
        }

        public String cardLastFour() {
                if (cardNumber == null || cardNumber.length() < 4) return null;
                return cardNumber.substring(cardNumber.length() - 4);
        }
}
