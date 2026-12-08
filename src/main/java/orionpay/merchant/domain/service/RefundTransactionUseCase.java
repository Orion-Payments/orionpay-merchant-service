package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.TransactionNotFoundException;
import orionpay.merchant.domain.model.Refund;
import orionpay.merchant.domain.model.Transaction;
import orionpay.merchant.domain.model.enums.TransactionStatus;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefundResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.RefundAgendaRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.LedgerRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Estorno de venda pelo lojista (FIN-17). Antes as validações rodavam e o código lançava "não implementado": o
 * portador nunca recebia o dinheiro de volta.
 *
 * <p>Fluxo: valida → manda o 0400 à rede (switch) → só com o "00" da rede grava o efeito na OrionPay
 * ({@link RefundLedgerService}). Recusa ou falta de resposta da rede não muda nada aqui; repetir é seguro, porque a
 * rede confirma um estorno repetido sem devolver de novo.
 *
 * <p>Cancelamento no mesmo dia: o 0400 vale até a venda ir no arquivo de compensação (corte das 22h). Depois disso, na
 * rede real, o estorno é um crédito ao portador (TC 06, SIM-09), que ainda não existe: a venda compensada é recusada
 * com mensagem clara, em vez de devolver ao portador e deixar a bandeira liquidar a venda mesmo assim.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundTransactionUseCase {

    private static final long REFUND_WINDOW_DAYS = 90;

    private final LedgerRepository ledgerRepository;
    private final AcquiringSwitchPort acquiringSwitch;
    private final RefundAgendaRepository agenda;
    private final RefundLedgerService refundLedgerService;

    @CacheEvict(value = "dashboard_summary", allEntries = true)
    public RefundResponse execute(UUID merchantId, RefundRequest request) {
        // Venda de outro lojista responde como inexistente (404)
        Transaction transaction = refundLedgerService.loadSale(merchantId, request.transactionId())
                .orElseThrow(() -> new TransactionNotFoundException(request.transactionId()));

        validate(transaction, merchantId);

        log.info("Estorno solicitado: venda {} NSU {} valor {} | motivo: {}",
                transaction.getId(), transaction.getNsu(), transaction.getAmount(), request.reason());

        Refund.Result network = acquiringSwitch.refundTransaction(Refund.Request.builder()
                        .originalTransactionId(transaction.getId())
                        .merchantId(merchantId)
                        .terminalSerialNumber(transaction.getSource() != null ? transaction.getSource().terminalSerialNumber() : null)
                        .amount(transaction.getAmount())
                        .originalNsu(transaction.getNsu())
                        .originalRrn(transaction.getRrn())
                        .originalAuthorizationCode(transaction.getAuthorizationCode())
                        .reason(request.reason())
                        .build())
                .orElseThrow(() -> new DomainException(
                        "Sem resposta da rede: o estorno não foi confirmado. Tente novamente em instantes.", "REFUND_NOT_CONFIRMED"));

        if (!network.approved()) {
            throw new DomainException(refusalMessage(network), "REFUND_DECLINED_" + network.getResponseCode());
        }

        RefundLedgerService.Outcome outcome;
        try {
            outcome = refundLedgerService.apply(merchantId, transaction.getId(), transaction.getNsu(), request.reason());
        } catch (RuntimeException e) {
            // A rede já devolveu ao portador e a OrionPay não gravou: alerta. Repetir o pedido grava (a rede confirma o
            // estorno repetido sem devolver de novo).
            log.error("ALERTA: estorno da venda {} aprovado na rede (NSU do estorno {}) mas não gravado: {}",
                    transaction.getId(), network.getNsuAcquirer(), e.getMessage(), e);
            throw e;
        }

        return new RefundResponse(
                transaction.getId(),
                TransactionStatus.REVERSED.name(),
                network.getNsuAcquirer(),
                outcome.cancelledFromAgenda(),
                outcome.debitedFromBalance(),
                outcome.alreadyReversed()
                        ? "Estorno já registrado."
                        : describe(outcome));
    }

    private void validate(Transaction transaction, UUID merchantId) {
        if (transaction.getStatus() == TransactionStatus.REVERSED) {
            throw new DomainException("Esta venda já foi estornada.", "ALREADY_REVERSED");
        }
        if (transaction.getStatus() != TransactionStatus.APPROVED) {
            throw new DomainException("Só vendas aprovadas podem ser estornadas. Situação atual: "
                    + transaction.getStatus().getDescription() + ".", "REFUND_NOT_ALLOWED");
        }
        if (ChronoUnit.DAYS.between(transaction.getCreatedAt(), LocalDateTime.now()) > REFUND_WINDOW_DAYS) {
            throw new DomainException("Prazo para estorno expirado (90 dias).", "REFUND_WINDOW_EXPIRED");
        }
        if (agenda.sentToClearing(transaction.getId())) {
            throw new DomainException("Esta venda já foi enviada para a bandeira (compensação do fim do dia). "
                    + "O estorno depois da compensação, por crédito ao portador, ainda não está disponível.",
                    "REFUND_AFTER_CLEARING");
        }
        // O que o lojista já recebeu desta venda volta do saldo dele: confere antes de mexer na rede
        BigDecimal received = agenda.receivedFromSale(merchantId, transaction.getId());
        if (received.signum() > 0 && ledgerRepository.findRealAvailableBalance(merchantId).compareTo(received) < 0) {
            throw new DomainException("Saldo insuficiente: R$ " + received.toPlainString()
                    + " desta venda já foram pagos a você e precisam voltar do seu saldo.", "INSUFFICIENT_BALANCE_FOR_REFUND");
        }
    }

    private static String refusalMessage(Refund.Result network) {
        return switch (network.getResponseCode()) {
            case "25" -> "A rede não encontrou a venda original para estornar.";
            case "91" -> "Sem resposta da rede: o estorno não foi confirmado. Tente novamente em instantes.";
            default -> "A rede recusou o estorno (código " + network.getResponseCode() + ").";
        };
    }

    private static String describe(RefundLedgerService.Outcome o) {
        if (o.debitedFromBalance().signum() > 0 && o.cancelledFromAgenda().signum() > 0) {
            return "Valor devolvido ao portador. Parcelas futuras canceladas e o que já foi pago debitado do seu saldo.";
        }
        if (o.debitedFromBalance().signum() > 0) {
            return "Valor devolvido ao portador e debitado do seu saldo.";
        }
        return "Valor devolvido ao portador. As parcelas da venda foram canceladas da sua agenda.";
    }
}
