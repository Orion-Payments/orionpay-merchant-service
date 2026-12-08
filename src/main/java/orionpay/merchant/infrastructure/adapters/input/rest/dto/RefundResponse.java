package orionpay.merchant.infrastructure.adapters.input.rest.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Resultado do estorno: a venda ficou REVERSED na rede e aqui.
 *
 * @param cancelledFromAgenda líquido das parcelas futuras canceladas (o lojista não vai mais receber)
 * @param debitedFromBalance  o que já tinha sido pago ao lojista e voltou do saldo dele
 */
public record RefundResponse(
        UUID transactionId,
        String status,
        String networkNsu,
        BigDecimal cancelledFromAgenda,
        BigDecimal debitedFromBalance,
        String message
) {}
