package orionpay.merchant.domain.excepion;

/**
 * Venda recusada (pelo autorizador, por falha de comunicação ou por dados de autorização incompletos).
 * O caso de uso grava a transação como DECLINED antes de lançar esta exceção; ela NÃO desfaz a
 * transação do banco (FIN-03). Outras DomainException continuam desfazendo.
 */
public class TransactionDeclinedException extends DomainException {

    public TransactionDeclinedException(String message, String code) {
        super(message, code);
    }
}
