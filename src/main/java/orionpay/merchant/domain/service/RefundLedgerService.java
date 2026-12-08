package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.model.enums.EntryType;
import orionpay.merchant.domain.model.enums.HouseAccount;
import orionpay.merchant.infrastructure.adapters.output.persistence.RefundAgendaRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.LedgerRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Efeito do estorno na OrionPay, depois que a rede aprovou o 0400 (FIN-17). Bean separado para o @Transactional valer
 * (a chamada à rede fica fora da transação, como no saque).
 * <ul>
 *   <li>a venda vira REVERSED;</li>
 *   <li>as parcelas ainda não pagas são canceladas (o lojista nunca recebeu esse dinheiro);</li>
 *   <li>o que já entrou no saldo (parcela paga ou antecipada) é debitado, com contrapartida na conta da casa de
 *       estornos (partida dobrada, ADR 0003). O reference_key 'REFUND_DEBIT:&lt;venda&gt;' impede débito duplo.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundLedgerService {

    public record Outcome(boolean alreadyReversed, BigDecimal cancelledFromAgenda, BigDecimal debitedFromBalance) {}

    private final RefundAgendaRepository agenda;
    private final LedgerRepository ledgerRepository;
    private final orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TransactionRepository transactionRepository;

    /** Venda do lojista, carregada numa transação (o mapeamento lê o lojista, que é LAZY). */
    @Transactional(readOnly = true)
    public java.util.Optional<orionpay.merchant.domain.model.Transaction> loadSale(UUID merchantId, UUID transactionId) {
        return transactionRepository.findByIdAndMerchantId(transactionId, merchantId);
    }

    @Transactional
    public Outcome apply(UUID merchantId, UUID transactionId, String nsu, String reason) {
        if (!agenda.lockIfApproved(transactionId)) {
            // Outro pedido gravou o estorno entre a checagem e agora (a rede confirma estorno repetido sem devolver
            // de novo): nada a fazer.
            return new Outcome(true, BigDecimal.ZERO, BigDecimal.ZERO);
        }

        BigDecimal received = agenda.receivedFromSale(merchantId, transactionId);
        BigDecimal cancelled = agenda.cancelOpenInstallments(transactionId);
        agenda.markReversed(transactionId);

        if (received.signum() > 0) {
            LedgerAccount account = ledgerRepository.findByMerchantId(merchantId)
                    .orElseThrow(() -> new DomainException("Conta contábil do lojista não encontrada.", "LEDGER_ACCOUNT_NOT_FOUND"));
            if (ledgerRepository.deductBalanceAtomic(merchantId, received) != 1) {
                // Desfaz tudo (inclusive o cancelamento das parcelas): o saldo baixou entre a checagem e o débito
                throw new DomainException("Saldo insuficiente para devolver os R$ " + received.toPlainString()
                        + " já recebidos desta venda.", "INSUFFICIENT_BALANCE_FOR_REFUND");
            }
            String description = "Estorno da venda NSU " + nsu + ": " + reason;
            ledgerRepository.saveEntry(account, received, EntryType.REFUND_DEBIT, description, transactionId, LocalDateTime.now());
            ledgerRepository.saveHouseEntry(HouseAccount.REFUND, received, EntryType.REFUND_DEBIT, 'C', description, transactionId);
        }

        log.info("Estorno gravado: venda {} REVERSED | parcelas canceladas R$ {} | debitado do saldo R$ {}",
                transactionId, cancelled, received);
        return new Outcome(false, cancelled, received);
    }
}
