package orionpay.merchant.domain.excepion;

import java.util.UUID;

/** Terminal inexistente ou de outro lojista (404 nos dois casos: não revela que o terminal existe). */
public class TerminalNotFoundException extends RuntimeException {
    public TerminalNotFoundException(UUID id) {
        super("Terminal não encontrado: " + id);
    }
}
