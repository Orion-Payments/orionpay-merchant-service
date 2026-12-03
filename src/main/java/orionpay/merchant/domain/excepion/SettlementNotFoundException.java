package orionpay.merchant.domain.excepion;

import java.util.UUID;

/**
 * Liquidação inexistente ou de outro lojista. As duas situações respondem 404,
 * para não revelar que o recurso existe (SEC-04).
 */
public class SettlementNotFoundException extends RuntimeException {

    public SettlementNotFoundException(UUID id) {
        super("Liquidação não encontrada com o ID: " + id);
    }
}
