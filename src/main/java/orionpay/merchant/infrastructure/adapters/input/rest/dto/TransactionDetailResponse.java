package orionpay.merchant.infrastructure.adapters.input.rest.dto;

import orionpay.merchant.domain.model.ExtratoTransactionDetail;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Detalhe de uma venda para o portal. Os nomes seguem o extrato ({@code cardBrand}, {@code cardLastFour},
 * {@code errorMessage}). Não leva o nome do portador (minimização, DB-14) nem dados além do BIN e dos 4 últimos.
 */
public record TransactionDetailResponse(
        UUID id,
        String nsu,
        String authCode,
        BigDecimal amount,
        BigDecimal netAmount,
        String productType,
        String status,
        String cardBrand,
        String cardBin,
        String cardLastFour,
        String entryMode,
        String terminalSerialNumber,
        String errorMessage,
        LocalDateTime createdAt
) {
    public static TransactionDetailResponse from(ExtratoTransactionDetail d) {
        return new TransactionDetailResponse(
                d.getId(),
                d.getNsu(),
                d.getAuthCode(),
                d.getAmount(),
                d.getNetAmount(),
                d.getProductType() != null ? d.getProductType().name() : null,
                d.getStatus(),
                d.getBrand(),
                d.getCardBin(),
                d.getLastFour(),
                d.getEntryMode(),
                d.getTerminalSerialNumber(),
                d.getRefusalReason(),
                d.getCreatedAt());
    }
}
