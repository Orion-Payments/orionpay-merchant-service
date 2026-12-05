package orionpay.merchant.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import orionpay.merchant.domain.model.TransactionEvent;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.domain.model.enums.TransactionStatus;
import orionpay.merchant.domain.service.SettlementCalculator;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettlementCalculatorTest {

    private final SettlementCalculator calculator = new SettlementCalculator();

    @Test
    @DisplayName("Deve balancear centavos na última parcela (10.00 em 3x)")
    void shouldBalancePenniesInLastInstallment() {
        TransactionEvent event = createEvent(new BigDecimal("10.00"), 3);
        BigDecimal mdrPercentage = new BigDecimal("0"); // Simplificando para focar no bruto

        List<SettlementCalculator.CalculatedInstallment> result = calculator.calculate(event, mdrPercentage);

        assertEquals(3, result.size());
        assertEquals(new BigDecimal("3.33"), result.get(0).getGrossAmount());
        assertEquals(new BigDecimal("3.33"), result.get(1).getGrossAmount());
        assertEquals(new BigDecimal("3.34"), result.get(2).getGrossAmount()); // Última parcela recebe o centavo de resíduo

        BigDecimal totalSum = result.stream()
                .map(SettlementCalculator.CalculatedInstallment::getGrossAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        assertEquals(new BigDecimal("10.00"), totalSum);
    }

    @Test
    @DisplayName("Deve validar comportamento com valor mínimo (0.01 em 2x)")
    void shouldHandleMinimumValuesInMultipleInstallments() {
        TransactionEvent event = createEvent(new BigDecimal("0.01"), 2);
        List<SettlementCalculator.CalculatedInstallment> result = calculator.calculate(event, BigDecimal.ZERO);

        assertEquals(2, result.size());
        assertEquals(new BigDecimal("0.00"), result.get(0).getGrossAmount());
        assertEquals(new BigDecimal("0.01"), result.get(1).getGrossAmount());

        BigDecimal totalSum = result.stream()
                .map(SettlementCalculator.CalculatedInstallment::getGrossAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        assertEquals(new BigDecimal("0.01"), totalSum);
    }

    /**
     * DB-06: propriedade das parcelas, para qualquer venda (semente fixa: o mesmo conjunto a cada execução).
     * - soma dos brutos == valor da venda;
     * - em cada parcela, taxa + líquido == bruto;
     * - soma dos líquidos == líquido gravado na venda (Transaction.calculateNetValue);
     * - nada negativo.
     */
    @Test
    @DisplayName("DB-06: parcelas somam a venda e cada parcela fecha bruto = taxa + líquido")
    void installmentsAlwaysAddUpToTheSale() {
        java.util.Random random = new java.util.Random(20261205L);
        for (int i = 0; i < 20_000; i++) {
            BigDecimal amount = BigDecimal.valueOf(1 + random.nextInt(9_999_999), 2); // 0,01 a 99.999,99
            int installments = 1 + random.nextInt(12);
            BigDecimal mdr = BigDecimal.valueOf(random.nextInt(1000), 2);              // 0,00% a 9,99%
            String caso = amount + " em " + installments + "x, MDR " + mdr + "%";

            List<SettlementCalculator.CalculatedInstallment> parcelas = calculator.calculate(createEvent(amount, installments), mdr);

            orionpay.merchant.domain.model.Transaction venda = new orionpay.merchant.domain.model.Transaction();
            venda.setAmount(amount);
            venda.calculateNetValue(mdr);

            BigDecimal somaBruto = BigDecimal.ZERO;
            BigDecimal somaLiquido = BigDecimal.ZERO;
            for (SettlementCalculator.CalculatedInstallment parcela : parcelas) {
                assertEquals(0, parcela.getGrossAmount().compareTo(parcela.getMdrAmount().add(parcela.getNetAmount())),
                        caso + ": parcela " + parcela.getInstallmentNumber() + " com bruto " + parcela.getGrossAmount()
                                + " != taxa " + parcela.getMdrAmount() + " + líquido " + parcela.getNetAmount());
                org.junit.jupiter.api.Assertions.assertTrue(parcela.getGrossAmount().signum() >= 0
                                && parcela.getMdrAmount().signum() >= 0 && parcela.getNetAmount().signum() >= 0,
                        caso + ": valor negativo na parcela " + parcela.getInstallmentNumber());
                somaBruto = somaBruto.add(parcela.getGrossAmount());
                somaLiquido = somaLiquido.add(parcela.getNetAmount());
            }
            assertEquals(installments, parcelas.size(), caso);
            assertEquals(0, somaBruto.compareTo(amount), caso + ": soma dos brutos " + somaBruto);
            assertEquals(0, somaLiquido.compareTo(venda.getNetAmount()),
                    caso + ": soma dos líquidos " + somaLiquido + " != líquido da venda " + venda.getNetAmount());
        }
    }

    private TransactionEvent createEvent(BigDecimal amount, int installments) {
        return TransactionEvent.builder()
                .id(UUID.randomUUID())
                .transactionId(UUID.randomUUID())
                .merchantId(UUID.randomUUID())
                .amount(amount)
                .installments(installments)
                .productType(ProductType.CREDIT_PARCELADO)
                .status(TransactionStatus.APPROVED)
                .occurredAt(LocalDateTime.now())
                .build();
    }
}
