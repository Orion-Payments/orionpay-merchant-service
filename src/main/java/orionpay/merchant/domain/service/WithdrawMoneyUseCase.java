package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import orionpay.merchant.application.ports.output.PaymentServicePort;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.IdempotencyException;
import orionpay.merchant.domain.excepion.PayoutPendingException;
import orionpay.merchant.domain.model.IdempotencyResult;
import orionpay.merchant.domain.model.PixEndToEndIdGenerator;
import orionpay.merchant.domain.service.withdraw.WithdrawalLedgerService;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.WithdrawRequest;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PayoutEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPayoutRepository;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.UUID;

/**
 * Saque do lojista: reserva o saldo, paga o PIX e confirma ou estorna.
 *
 * Este caso de uso só orquestra e NÃO é transacional: a chamada ao PIX fica fora de qualquer transação de banco.
 * As operações de saldo (reservar, confirmar, estornar, marcar espera) estão no {@link WithdrawalLedgerService},
 * cada uma na sua transação (FIN-01: antes eram chamadas internas e o @Transactional era ignorado; FIN-02: o
 * estorno é atômico e acontece uma única vez por saque).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawMoneyUseCase {

    static final String PAYOUT_PENDING_MESSAGE = "Seu saque está sendo processado pelo banco.";
    static final String PAYOUT_FAILED_MESSAGE = "O banco não concluiu o saque; o valor voltou para o seu saldo.";

    private final JpaPayoutRepository payoutRepository;
    private final PaymentServicePort paymentService;
    private final IdempotencyService idempotencyService;
    private final PixEndToEndIdGenerator endToEndIdGenerator;
    private final WithdrawalLedgerService ledgerService;

    /**
     * @param merchantId lojista autenticado, vindo do token (SEC-01). Nunca do corpo da requisição.
     */
    @CacheEvict(value = "dashboard_summary", key = "#merchantId")
    public void execute(UUID merchantId, WithdrawRequest request, String idempotencyKey) {
        // A chave vem antes da checagem de saque em andamento: a repetição de um saque que deu timeout tem o
        // próprio saque em andamento e precisa receber a mesma resposta (FIN-05), não ACTIVE_WITHDRAWAL.
        IdempotencyResult cachedResult = idempotencyService.checkAndLock(idempotencyKey);
        if (cachedResult != null) {
            replay(merchantId, cachedResult, idempotencyKey);
            return;
        }
        try {
            checkActiveWithdrawals(merchantId);
        } catch (DomainException e) {
            idempotencyService.releaseLock(idempotencyKey);
            throw e;
        }

        PayoutEntity payout = null;
        try {
            log.info("Iniciando saque: merchant {} | valor {}", merchantId, request.amount());

            // 1. Reserva (transação própria, tudo ou nada). FIN-09: id fim a fim do PIX gravado antes do banco.
            payout = ledgerService.reserve(merchantId, request.amount(), request.pixKey(), endToEndIdGenerator.generate());

            // 2. PIX, fora de qualquer transação de banco
            boolean success = paymentService.processPixPayout(request.pixKey(), request.amount(), payout.getExternalReference());

            if (success) {
                confirmPayout(payout, idempotencyKey);
            } else {
                failPayout(payout, idempotencyKey, "O banco recusou o pagamento.");
                throw new DomainException("O banco recusou o pagamento.", "PAYOUT_REJECTED");
            }
        } catch (DomainException e) {
            if (WithdrawalLedgerService.ACTIVE_WITHDRAWAL.equals(e.getCode())) {
                // FIN-04: nada foi reservado; a mesma chave pode ser usada de novo quando o saque em andamento acabar
                idempotencyService.releaseLock(idempotencyKey);
            } else {
                idempotencyService.saveError(idempotencyKey, e.getMessage());
            }
            throw e;
        } catch (Exception e) {
            log.error("Erro no saque do merchant {}: {}", merchantId, e.getMessage());
            handleWithdrawalError(payout, idempotencyKey, e);
        }
    }

    /**
     * Resposta para uma chave já usada.
     * - SUCCESS: saque feito.
     * - PENDING_CONFIRMATION (timeout do PIX, FIN-05): confere o saque no banco. Ainda aguardando: o mesmo 202.
     *   O payout resolveu (stuckWithdrawalJob, ADR 0002): devolve o resultado final e grava na chave.
     * - ERROR: o mesmo erro.
     */
    private void replay(UUID merchantId, IdempotencyResult cached, String idempotencyKey) {
        if ("SUCCESS".equals(cached.getStatus())) {
            return;
        }
        if (IdempotencyService.PENDING_CONFIRMATION.equals(cached.getStatus())) {
            PayoutEntity payout = payoutRepository.findById(UUID.fromString(String.valueOf(cached.getResponseBody())))
                    .filter(p -> merchantId.equals(p.getMerchantId())) // chave de outro lojista não revela nada
                    .orElseThrow(() -> new IdempotencyException("Chave de idempotência já utilizada."));
            switch (payout.getStatus()) {
                case COMPLETED -> idempotencyService.saveSuccess(idempotencyKey, "Saque realizado com sucesso");
                case FAILED -> {
                    idempotencyService.saveError(idempotencyKey, PAYOUT_FAILED_MESSAGE);
                    throw new DomainException(PAYOUT_FAILED_MESSAGE, "PAYOUT_FAILED");
                }
                default -> throw new PayoutPendingException(PAYOUT_PENDING_MESSAGE);
            }
            return;
        }
        throw new IdempotencyException(cached.getErrorMessage());
    }

    /** Banco confirmou o PIX. */
    public void confirmPayout(PayoutEntity payout, String idempotencyKey) {
        ledgerService.confirm(payout.getId());
        idempotencyService.saveSuccess(idempotencyKey, "Saque realizado com sucesso");
    }

    /** Banco recusou o PIX: devolve o valor uma única vez (FIN-02). */
    public void failPayout(PayoutEntity payout, String idempotencyKey, String reason) {
        boolean reversed = ledgerService.fail(payout.getId());
        if (!reversed) {
            log.info("Saque {} já estava resolvido; estorno não repetido.", payout.getId());
        }
        idempotencyService.saveError(idempotencyKey, reason);
    }

    private void handleWithdrawalError(PayoutEntity payout, String idempotencyKey, Exception e) {
        String errorMsg = e.getMessage() != null ? e.getMessage().toLowerCase() : "";
        boolean isTimeout = e.getCause() instanceof SocketTimeoutException
                || errorMsg.contains("timeout")
                || errorMsg.contains("504");

        if (isTimeout && payout != null) {
            log.error("TIMEOUT no PIX (saque {}): fica aguardando o banco; o payout resolve depois (ADR 0002).", payout.getId());
            ledgerService.markWaitingBankConfirmation(payout.getId());
            idempotencyService.savePendingConfirmation(idempotencyKey, payout.getId()); // FIN-05
            throw new PayoutPendingException(PAYOUT_PENDING_MESSAGE);
        }

        if (payout != null) {
            failPayout(payout, idempotencyKey, e.getMessage());
        } else {
            idempotencyService.releaseLock(idempotencyKey);
        }
        throw new DomainException("Falha no saque: " + e.getMessage(), "PAYOUT_ERROR");
    }

    /**
     * Falha rápida, sem pegar a chave de idempotência. Não basta sozinha (roda fora de transação: duas requisições
     * simultâneas passam); quem garante é o índice único da V8, traduzido no {@link WithdrawalLedgerService#reserve}.
     */
    private void checkActiveWithdrawals(UUID merchantId) {
        boolean hasPending = payoutRepository.existsByMerchantIdAndStatusIn(merchantId,
                List.of(PayoutEntity.PayoutStatus.PENDING, PayoutEntity.PayoutStatus.WAITING_BANK_CONFIRMATION));
        if (hasPending) {
            throw new DomainException("Existe um saque em andamento.", WithdrawalLedgerService.ACTIVE_WITHDRAWAL);
        }
    }
}
