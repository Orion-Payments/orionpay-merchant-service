package orionpay.merchant.domain.excepion;

/** O pedido conflita com o estado atual (ex.: serial de terminal já em uso, terminal cancelado). Responde 409. */
public class ConflictException extends DomainException {
    public ConflictException(String message, String code) {
        super(message, code);
    }
}
