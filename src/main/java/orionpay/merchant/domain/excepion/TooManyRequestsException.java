package orionpay.merchant.domain.excepion;

/** Limite de uso atingido (ex.: envio de comprovante, SEC-05). Vira HTTP 429. */
public class TooManyRequestsException extends RuntimeException {
    public TooManyRequestsException(String message) {
        super(message);
    }
}
