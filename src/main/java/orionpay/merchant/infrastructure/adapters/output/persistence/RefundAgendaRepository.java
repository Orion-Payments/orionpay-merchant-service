package orionpay.merchant.infrastructure.adapters.output.persistence;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * O que o estorno de uma venda precisa saber e mudar na agenda (FIN-17).
 * Tudo em SQL: lê tabelas de outros serviços (visa_interchange) e muda status em lote.
 */
@Repository
@RequiredArgsConstructor
public class RefundAgendaRepository {

    private final JdbcTemplate jdbc;

    /**
     * Quanto desta venda já entrou no saldo do lojista: créditos de parcela paga (CREDIT, gravado pelo settlement) e de
     * parcela antecipada (PREPAYMENT_CREDIT, já líquido da taxa). O correlation_id desses lançamentos é o id da parcela.
     */
    public BigDecimal receivedFromSale(UUID merchantId, UUID transactionId) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(e.amount), 0)
                FROM accounting.ledger_entry e
                JOIN accounting.ledger_account a ON a.id = e.account_id
                JOIN ops.settlement_entry s ON s.id = e.correlation_id
                WHERE s.transaction_id = ? AND a.merchant_id = ? AND e.type IN ('CREDIT', 'PREPAYMENT_CREDIT')
                """, BigDecimal.class, transactionId, merchantId);
    }

    /** Cancela as parcelas que ainda não foram pagas nem antecipadas. Devolve o líquido cancelado. */
    public BigDecimal cancelOpenInstallments(UUID transactionId) {
        BigDecimal open = jdbc.queryForObject("""
                SELECT COALESCE(SUM(net_amount), 0) FROM ops.settlement_entry
                WHERE transaction_id = ? AND status IN ('PENDING', 'SCHEDULED', 'BLOCKED')
                """, BigDecimal.class, transactionId);
        jdbc.update("""
                UPDATE ops.settlement_entry SET status = 'CANCELLED', updated_at = now()
                WHERE transaction_id = ? AND status IN ('PENDING', 'SCHEDULED', 'BLOCKED')
                """, transactionId);
        return open;
    }

    public int countOpenInstallments(UUID transactionId) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ops.settlement_entry
                WHERE transaction_id = ? AND status IN ('PENDING', 'SCHEDULED', 'BLOCKED')
                """, Integer.class, transactionId);
        return n == null ? 0 : n;
    }

    /**
     * A venda já foi no arquivo de compensação da bandeira (interchange, corte das 22h)? Depois disso o 0400 não vale
     * mais na rede: o estorno vira crédito ao portador (TC 06), que ainda não existe. Sem o schema do interchange
     * (ex.: testes), considera não compensada.
     */
    public boolean sentToClearing(UUID transactionId) {
        Boolean exists = jdbc.queryForObject("SELECT to_regclass('visa_interchange.visa_clearing_sent') IS NOT NULL", Boolean.class);
        if (!Boolean.TRUE.equals(exists)) return false;
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM visa_interchange.visa_clearing_sent WHERE transaction_id = ?", Integer.class, transactionId);
        return n != null && n > 0;
    }

    /** Trava a venda e diz se ela ainda está APPROVED (dois estornos simultâneos não gravam duas vezes). */
    public boolean lockIfApproved(UUID transactionId) {
        String status = jdbc.queryForObject(
                "SELECT status FROM core.transaction WHERE id = ? FOR UPDATE", String.class, transactionId);
        return "APPROVED".equals(status);
    }

    public void markReversed(UUID transactionId) {
        jdbc.update("UPDATE core.transaction SET status = 'REVERSED' WHERE id = ? AND status = 'APPROVED'", transactionId);
    }
}
