package orionpay.merchant.infrastructure.adapters.output.persistence.audit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * DB-04 (ADR 0003): alerta journal desbalanceado.
 *
 * A trigger trg_journal_balanced (migration V7) já rejeita journal novo desbalanceado no COMMIT. Este job pega o que
 * escapa dela: trigger desligada, carga com session_replication_role = replica, correção manual. Journals legados
 * (anteriores à V7, um lado só) ficam de fora.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JournalBalanceAuditJob {

    static final String UNBALANCED_SQL = """
            SELECT j.id
              FROM accounting.journal j
              JOIN accounting.ledger_entry e ON e.journal_id = j.id
             WHERE NOT j.legacy
             GROUP BY j.id
            HAVING count(*) < 2
                OR count(*) FILTER (WHERE e.side IS NULL) > 0
                OR COALESCE(sum(e.amount) FILTER (WHERE e.side = 'D'), 0)
                   <> COALESCE(sum(e.amount) FILTER (WHERE e.side = 'C'), 0)
             LIMIT 50""";

    private final JdbcTemplate jdbc;

    @Scheduled(fixedDelayString = "${orionpay.ledger.audit-interval:PT10M}", initialDelayString = "PT1M")
    public void run() {
        List<UUID> unbalanced = findUnbalancedJournals();
        if (!unbalanced.isEmpty()) {
            log.error("DB-04: {} journal(s) desbalanceado(s) no razão (débitos ≠ créditos ou um lado só). Primeiros: {}",
                    unbalanced.size(), unbalanced);
        }
    }

    /** Journals não legados desbalanceados (até 50). Vazio = razão consistente. */
    public List<UUID> findUnbalancedJournals() {
        return jdbc.queryForList(UNBALANCED_SQL, UUID.class);
    }
}
