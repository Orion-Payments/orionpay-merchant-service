package orionpay.merchant.domain.model;

import orionpay.merchant.domain.model.enums.ProductType;

import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Value
@Builder
public class ExtratoTransactionDetail {
    UUID id;            // ID Interno (image_c3518d.png)
    String externalId;  // tx_123456
    String nsu;
    BigDecimal amount;  // Valor Bruto
    LocalDateTime createdAt;
    String status;      // Capturado, Negado, etc.

    // Dados do Cartão
    String brand;       // VISA, MASTERCARD
    String cardBin;     // 411111
    String lastFour;    // 1234
    String holderName;  // Nome do Portador

    // Dados de Origem (image_c51bc5.png)
    String terminalSerialNumber;
    String entryMode;   // CHIP, CONTACTLESS, MANUAL
    String authCode;    // Código de autorização do adquirente

    // Para o detalhe do portal (GET /transactions/{id}/detail)
    BigDecimal netAmount;       // Valor líquido (depois do MDR)
    ProductType productType;    // DEBIT, CREDIT_A_VISTA, CREDIT_PARCELADO
    String refusalReason;       // Motivo da recusa (venda negada)
}