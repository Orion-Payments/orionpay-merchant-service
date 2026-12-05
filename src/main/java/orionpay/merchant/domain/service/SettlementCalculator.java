package orionpay.merchant.domain.service;

import lombok.Builder;
import lombok.Data;
import orionpay.merchant.domain.model.TransactionEvent;
import orionpay.merchant.domain.model.enums.ProductType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Calculador de parcelas com ajuste de precisão financeira e respeito aos prazos de liquidação (D+N).
 */
public class SettlementCalculator {

    @Data
    @Builder
    public static class CalculatedInstallment {
        private int installmentNumber;
        private BigDecimal grossAmount;
        private BigDecimal mdrAmount;
        private BigDecimal netAmount;
        private LocalDateTime expectedSettlementDate;
    }

    public List<CalculatedInstallment> calculate(TransactionEvent event, BigDecimal mdrPercentage) {
        int installmentsCount = (event.installments() != null && event.installments() > 0) ? event.installments() : 1;
        
        if (installmentsCount < 1) {
            throw new IllegalArgumentException("O número de parcelas deve ser maior ou igual a 1.");
        }

        // DB-06: a taxa total usa a mesma conta do líquido gravado na venda (Transaction.calculateNetValue), para a
        // soma dos líquidos das parcelas bater com core.transaction.net_amount.
        BigDecimal totalMdrAmount = event.amount().multiply(mdrPercentage)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal count = BigDecimal.valueOf(installmentsCount);

        // Divide só o bruto e a taxa (centavos inteiros, resto na última parcela). O líquido de cada parcela é
        // bruto - taxa: arredondado à parte, ele perdia ou criava 1 centavo (bruto != taxa + líquido).
        BigDecimal baseGross = event.amount().divide(count, 2, RoundingMode.DOWN);
        BigDecimal baseMdr = totalMdrAmount.divide(count, 2, RoundingMode.DOWN);
        BigDecimal lastGross = event.amount().subtract(baseGross.multiply(BigDecimal.valueOf(installmentsCount - 1L)));
        BigDecimal lastMdr = totalMdrAmount.subtract(baseMdr.multiply(BigDecimal.valueOf(installmentsCount - 1L)));

        List<CalculatedInstallment> calculated = new ArrayList<>();

        for (int i = 1; i <= installmentsCount; i++) {
            boolean last = i == installmentsCount;
            BigDecimal installmentGross = last ? lastGross : baseGross;
            BigDecimal installmentMdr = last ? lastMdr : baseMdr;
            BigDecimal installmentNet = installmentGross.subtract(installmentMdr);

            // CORREÇÃO DA DATA DE LIQUIDAÇÃO:
            // 1. Pega os dias padrão do produto (DEBIT = 1, CREDIT = 30)
            int baseDays = event.productType().getSettlementDays();
            
            // 2. Calcula a data base (D+1 ou D+30)
            LocalDateTime baseDate = event.occurredAt().plusDays(baseDays);
            
            // 3. Se for parcelado (i > 1), adicionamos meses extras sobre a data base
            LocalDateTime expectedDate = baseDate.plusMonths(i - 1L);

            calculated.add(CalculatedInstallment.builder()
                    .installmentNumber(i)
                    .grossAmount(installmentGross)
                    .mdrAmount(installmentMdr)
                    .netAmount(installmentNet)
                    .expectedSettlementDate(expectedDate)
                    .build());
        }

        return calculated;
    }
}
