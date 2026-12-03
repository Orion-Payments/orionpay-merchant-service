package orionpay.merchant.domain.service;

import com.rabbitmq.client.Channel;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DataIntegrityViolationException;
import orionpay.merchant.domain.excepion.BusinessResilienceException;
import orionpay.merchant.domain.model.LedgerAccount;
import orionpay.merchant.domain.model.TransactionEvent;
import orionpay.merchant.domain.model.enums.SettlementStatus;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.SettlementEntryEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaDailySummaryRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaSettlementEntryRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.LedgerRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.PricingRepository;
import orionpay.merchant.config.RabbitMQConfig; // CORRIGIDO: Novo pacote

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Log4j2
@Service
@RequiredArgsConstructor
public class SettlementService {

    private final JpaSettlementEntryRepository settlementRepository;
    private final JpaDailySummaryRepository dailySummaryRepository;
    private final PricingRepository pricingRepository;
    private final LedgerRepository ledgerRepository;
    private final RedisTemplate<String, String> redisTemplate;
    private final SettlementCalculator settlementCalculator = new SettlementCalculator();
    private final ObjectProvider<SettlementService> selfProvider;

    private static final String IDEMPOTENCY_PREFIX = "settlement:lock:";
    private static final Duration LOCK_TTL = Duration.ofHours(48);

    @RabbitListener(queues = RabbitMQConfig.SETTLEMENT_PROCESS_QUEUE, ackMode = "MANUAL")
    @Transactional(noRollbackFor = BusinessResilienceException.class)
    @Bulkhead(name = "settlementEngine", type = Bulkhead.Type.SEMAPHORE)
    public void processTransactionSettlement(TransactionEvent event, Channel channel, @Header(AmqpHeaders.DELIVERY_TAG) long tag) throws IOException {
        String idempotencyKey = IDEMPOTENCY_PREFIX + event.transactionId();

        try {
            log.info("Iniciando orquestração de liquidação | Transação: {}", event.transactionId());

            Boolean isNewRequest = redisTemplate.opsForValue().setIfAbsent(idempotencyKey, "PROCESSING", LOCK_TTL);
            if (Boolean.FALSE.equals(isNewRequest)) {
                log.info("Idempotência acionada (Redis): Transação {} já processada ou em andamento. Enviando ACK.", event.transactionId());
                channel.basicAck(tag, false);
                return;
            }

            var pricing = pricingRepository.findCurrentPricing(event.merchantId(), event.productType())
                    .orElseThrow(() -> new BusinessResilienceException("Precificação não encontrada p/ " + event.productType(), "CONFIG_PENDING"));

            List<SettlementCalculator.CalculatedInstallment> calculatedInstallments = 
                settlementCalculator.calculate(event, pricing.getMdrPercentage());

            selfProvider.getIfAvailable().ensureLedgerAccountExists(event.merchantId());

            for (SettlementCalculator.CalculatedInstallment installment : calculatedInstallments) {
                selfProvider.getIfAvailable().processSingleInstallment(event, installment, pricing.getMdrPercentage(), calculatedInstallments.size());
            }

            dailySummaryRepository.upsertDailyMetrics(
                    event.merchantId(),
                    event.occurredAt().toLocalDate(),
                    event.amount(),
                    calculatedInstallments.stream().map(SettlementCalculator.CalculatedInstallment::getNetAmount).reduce(BigDecimal.ZERO, BigDecimal::add),
                    1,
                    1
            );

            redisTemplate.opsForValue().set(idempotencyKey, "COMPLETED", LOCK_TTL);
            channel.basicAck(tag, false);
            log.info("Orquestração de liquidação finalizada com sucesso para transação: {}", event.transactionId());

        } catch (BusinessResilienceException e) {
            log.error("Configuração Pendente: {}. O registro será mantido como PENDING para intervenção manual.", e.getMessage());
            channel.basicAck(tag, false);
        } catch (DataIntegrityViolationException e) {
            log.info("Idempotência acionada (DB): Transação {} já processada. Ignorando duplicidade e enviando ACK.", event.transactionId());
            channel.basicAck(tag, false);
        } catch (Exception e) {
            log.error("Erro fatal na orquestração de liquidação: {}. Causa: {}", event.transactionId(), e.getMessage());
            redisTemplate.delete(idempotencyKey);
            channel.basicNack(tag, false, false);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void ensureLedgerAccountExists(UUID merchantId) {
        if (ledgerRepository.findByMerchantId(merchantId).isPresent()) {
            return;
        }

        try {
            log.info("Tentando criar conta contábil p/ lojista: {}", merchantId);
            LedgerAccount newAccount = LedgerAccount.create(
                    UUID.randomUUID(),
                    merchantId,
                    "ACC-" + merchantId.toString().substring(0, 8).toUpperCase(),
                    BigDecimal.ZERO
            );
            ledgerRepository.saveAccount(newAccount);
        } catch (DataIntegrityViolationException e) {
            log.info("Idempotência acionada (Ledger): Conta já existe para o lojista {}.", merchantId);
        }
    }

    /**
     * Registra a parcela na agenda de recebíveis (ops.settlement_entry) como SCHEDULED.
     *
     * DB-01/DB-02: este serviço NÃO credita o saldo do lojista. O saldo (accounting.ledger_account)
     * representa só dinheiro liberado e é creditado por quem libera o dinheiro: o settlement-service,
     * no pagamento de cada parcela, e a antecipação (PrepaymentUseCase).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void processSingleInstallment(
            TransactionEvent event,
            SettlementCalculator.CalculatedInstallment installment,
            BigDecimal mdrPercentage,
            int totalInstallments
    ) {
        Optional<SettlementEntryEntity> existingEntry = settlementRepository.findByTransactionIdAndInstallmentNumber(
                event.transactionId(), installment.getInstallmentNumber());

        if (existingEntry.isPresent()) {
            SettlementEntryEntity entry = existingEntry.get();
            if (entry.getStatus() == SettlementStatus.PENDING) {
                // Parcela gravada pelo fluxo antigo, que esperava o crédito no ledger: só agenda.
                entry.setStatus(SettlementStatus.SCHEDULED);
                settlementRepository.save(entry);
                log.info("Parcela {} da transação {} promovida de PENDING para SCHEDULED.",
                        installment.getInstallmentNumber(), event.transactionId());
            } else {
                log.info("Ignorando processamento: Parcela {} já em estado {}.", installment.getInstallmentNumber(), entry.getStatus());
            }
            return;
        }

        SettlementEntryEntity settlementEntry = SettlementEntryEntity.builder()
                .transactionId(event.transactionId())
                .merchantId(event.merchantId())
                .installmentNumber(installment.getInstallmentNumber())
                .totalInstallments(totalInstallments)
                .terminalId(event.terminalId())
                .amount(installment.getGrossAmount())
                .originalAmount(event.amount())
                .mdrPercentage(mdrPercentage)
                .mdrAmount(installment.getMdrAmount())
                .netAmount(installment.getNetAmount())
                .expectedSettlementDate(installment.getExpectedSettlementDate())
                .status(SettlementStatus.SCHEDULED)
                .processedAt(LocalDateTime.now())
                .build();

        try {
            settlementRepository.saveAndFlush(settlementEntry);
            log.info("Parcela {} da transação {} agendada para {}.", installment.getInstallmentNumber(),
                    event.transactionId(), installment.getExpectedSettlementDate());
        } catch (DataIntegrityViolationException e) {
            log.info("Idempotência acionada (DB): Parcela {} da transação {} já processada. Ignorando duplicidade.",
                    installment.getInstallmentNumber(), event.transactionId());
        }
    }
}
