package orionpay.merchant.domain.service.withdraw;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.InsufficientFundsException;
import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.model.enums.EntryType;
import orionpay.merchant.domain.model.enums.HouseAccount;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.PayoutEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaPayoutRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.LedgerRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Operações de saldo do saque, cada uma numa transação de verdade (FIN-01).
 *
 * Ficam num bean separado do WithdrawMoneyUseCase de propósito: chamadas internas (this.metodo()) não passam
 * pelo proxy do Spring, então o @Transactional era ignorado e cada repositório gravava sozinho. A chamada ao
 * PIX continua no caso de uso, FORA de qualquer transação.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalLedgerService {

    /** Código de erro de saque em andamento (FIN-04). */
    public static final String ACTIVE_WITHDRAWAL = "ACTIVE_WITHDRAWAL";
    private static final String ACTIVE_WITHDRAWAL_INDEX = "ux_payout_active_per_merchant";

    private final LedgerRepository ledgerRepository;
    private final JpaPayoutRepository payoutRepository;

    /**
     * Reserva: débito atômico do saldo + saque PENDING (com o id fim a fim do PIX) + lançamento DEBIT:&lt;id&gt;.
     * Tudo ou nada: se qualquer passo falhar, o saldo não muda.
     */
    @Transactional(rollbackFor = Exception.class)
    public PayoutEntity reserve(UUID merchantId, BigDecimal amount, String pixKey, String endToEndId) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new DomainException("O valor do saque deve ser estritamente maior que zero.", "INVALID_AMOUNT");
        }
        if (ledgerRepository.deductBalanceAtomic(merchantId, amount) == 0) {
            log.warn("Saque recusado por saldo insuficiente: merchant {} valor {}", merchantId, amount);
            throw new InsufficientFundsException("Saldo insuficiente para saque ou erro de concorrência.");
        }
        LedgerAccount account = ledgerRepository.findByMerchantId(merchantId)
                .orElseThrow(() -> new DomainException("Conta contábil não encontrada após dedução."));

        PayoutEntity payout = new PayoutEntity();
        payout.setMerchantId(merchantId);
        payout.setAmount(amount);
        payout.setPixKey(pixKey);
        payout.setStatus(PayoutEntity.PayoutStatus.PENDING);
        payout.setExternalReference(endToEndId); // FIN-09: gravado antes de chamar o banco
        payout = payoutRepository.save(payout);
        try {
            // FIN-04: grava já, para o índice ux_payout_active_per_merchant barrar um segundo saque em andamento
            // aqui dentro (e não no COMMIT). A exceção desfaz a reserva inteira, débito incluído.
            payoutRepository.flush();
        } catch (DataIntegrityViolationException e) {
            if (isActiveWithdrawalViolation(e)) {
                log.warn("Saque recusado: merchant {} já tem um saque em andamento (FIN-04).", merchantId);
                throw new DomainException("Existe um saque em andamento.", ACTIVE_WITHDRAWAL);
            }
            throw e;
        }
        payout.setExternalReference(endToEndId);

        ledgerRepository.saveEntry(account, amount, EntryType.DEBIT, "Saque PIX - ID: " + payout.getId(),
                payout.getId(), LocalDateTime.now());
        // DB-04: contrapartida (saques a pagar)
        ledgerRepository.saveHouseEntry(HouseAccount.PAYOUT, amount, EntryType.DEBIT, 'C',
                "Saque PIX a pagar - ID: " + payout.getId(), payout.getId());
        return payout;
    }

    /** Banco confirmou: PENDING/WAITING -> COMPLETED. O DEBIT da reserva já baixou o saldo; nada a lançar. */
    @Transactional(rollbackFor = Exception.class)
    public void confirm(UUID payoutId) {
        PayoutEntity payout = payoutRepository.findByIdForUpdate(payoutId)
                .orElseThrow(() -> new DomainException("Saque não encontrado: " + payoutId));
        if (payout.getStatus() == PayoutEntity.PayoutStatus.COMPLETED) {
            return;
        }
        payout.setStatus(PayoutEntity.PayoutStatus.COMPLETED);
        payout.setCompletedAt(LocalDateTime.now());
        payoutRepository.save(payout);
    }

    /**
     * Banco recusou: FAILED e devolve o valor (FIN-02).
     * - Trava a linha do saque (FOR UPDATE) e só estorna se ainda não estava FAILED/COMPLETED: duas chamadas
     *   para o mesmo saque creditam uma única vez.
     * - Crédito atômico no saldo (UPDATE balance = balance + valor), sem ler-alterar-gravar: estornos simultâneos
     *   de saques diferentes não se perdem.
     * - Lançamento CREDIT:&lt;id do saque&gt; (a mesma chave do payout, ADR 0002; o índice único barra duplicata).
     *
     * @return true se estornou agora; false se o saque já estava resolvido
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean fail(UUID payoutId) {
        PayoutEntity payout = payoutRepository.findByIdForUpdate(payoutId)
                .orElseThrow(() -> new DomainException("Saque não encontrado: " + payoutId));
        if (payout.getStatus() == PayoutEntity.PayoutStatus.FAILED
                || payout.getStatus() == PayoutEntity.PayoutStatus.COMPLETED) {
            return false;
        }
        payout.setStatus(PayoutEntity.PayoutStatus.FAILED);
        payoutRepository.save(payout);

        if (ledgerRepository.creditBalanceAtomic(payout.getMerchantId(), payout.getAmount()) == 0) {
            throw new DomainException("Conta contábil não encontrada para estornar o saque " + payoutId);
        }
        LedgerAccount account = ledgerRepository.findByMerchantId(payout.getMerchantId())
                .orElseThrow(() -> new DomainException("Conta contábil não encontrada para estornar o saque " + payoutId));
        ledgerRepository.saveEntry(account, payout.getAmount(), EntryType.CREDIT,
                "Estorno de Saque (Falha) - Ref: " + payout.getId(), payout.getId(), LocalDateTime.now());
        // DB-04: contrapartida (o saque a pagar deixa de existir)
        ledgerRepository.saveHouseEntry(HouseAccount.PAYOUT, payout.getAmount(), EntryType.CREDIT, 'D',
                "Estorno de Saque (Falha) - Ref: " + payout.getId(), payout.getId());
        return true;
    }

    /** Timeout do banco: o saque fica aguardando; quem resolve depois é o stuckWithdrawalJob do payout (ADR 0002). */
    @Transactional(rollbackFor = Exception.class)
    public void markWaitingBankConfirmation(UUID payoutId) {
        payoutRepository.findByIdForUpdate(payoutId).ifPresent(payout -> {
            if (payout.getStatus() == PayoutEntity.PayoutStatus.PENDING) {
                payout.setStatus(PayoutEntity.PayoutStatus.WAITING_BANK_CONFIRMATION);
                payoutRepository.save(payout);
            }
        });
    }

    private static boolean isActiveWithdrawalViolation(DataIntegrityViolationException e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c.getMessage() != null && c.getMessage().contains(ACTIVE_WITHDRAWAL_INDEX)) {
                return true;
            }
        }
        return false;
    }
}
