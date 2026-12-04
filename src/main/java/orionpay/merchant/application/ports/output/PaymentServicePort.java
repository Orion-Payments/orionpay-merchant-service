package orionpay.merchant.application.ports.output;

import java.math.BigDecimal;

public interface PaymentServicePort {
    /**
     * @param endToEndId id fim a fim do PIX (FIN-09), já gravado no saque; o banco usa esse id e é por ele que
     *                   o payout consulta o banco se o saque ficar preso por timeout (ADR 0002)
     */
    boolean processPixPayout(String pixKey, BigDecimal amount, String endToEndId);
}
