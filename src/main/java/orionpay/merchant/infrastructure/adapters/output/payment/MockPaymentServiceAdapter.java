package orionpay.merchant.infrastructure.adapters.output.payment;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import orionpay.merchant.application.ports.output.PaymentServicePort;

import java.math.BigDecimal;

@Slf4j
@Service
public class MockPaymentServiceAdapter implements PaymentServicePort {

    @Override
    public boolean processPixPayout(String pixKey, BigDecimal amount, String endToEndId) {
        // Construindo um JSON simples para logar o que seria enviado
        String jsonPayload = String.format("{\"pixKey\": \"%s\", \"amount\": %s, \"endToEndId\": \"%s\"}", pixKey, amount.toPlainString(), endToEndId);
        log.info(">>> [MOCK PIX SERVICE] Enviando para o switch: {}", jsonPayload);

        // Simulação de sucesso imediato
        log.info(">>> [MOCK PIX SERVICE] Pix realizado com sucesso!");
        return true;
    }
}
