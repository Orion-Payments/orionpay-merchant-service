package orionpay.merchant.domain.model.enums;

/**
 * DB-04 (ADR 0003): contas da casa (OrionPay) que recebem a contrapartida dos lançamentos do lojista.
 * Criadas pela migration V7 (accounting.ledger_account, kind = 'HOUSE').
 */
public enum HouseAccount {
    /** Liquidação a pagar ao lojista: contrapartida do crédito de parcela (settlement). */
    SETTLEMENT("HOUSE_SETTLEMENT"),
    /** Antecipação concedida: contrapartida do crédito antecipado e da taxa. */
    ANTICIPATION("HOUSE_ANTICIPATION"),
    /** Receita de taxas (taxa de antecipação). */
    FEE_REVENUE("HOUSE_FEE_REVENUE"),
    /** Saques a pagar / banco: contrapartida do saque e do estorno de saque. */
    PAYOUT("HOUSE_PAYOUT"),
    /** Estornos de venda: contrapartida da reserva, baixa e reversão de estorno. */
    REFUND("HOUSE_REFUND");

    private final String code;

    HouseAccount(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
