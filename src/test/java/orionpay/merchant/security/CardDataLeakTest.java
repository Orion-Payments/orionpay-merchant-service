package orionpay.merchant.security;

import org.junit.jupiter.api.Test;
import orionpay.merchant.domain.model.Authorization;
import orionpay.merchant.domain.model.enums.ProductType;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TransactionRequest;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-06: PAN, CVV e PIN block nunca aparecem no toString() (que é o que vai para log e mensagens de exceção).
 */
class CardDataLeakTest {

    private static final String PAN = "4111111111111111";
    private static final String CVV = "987";
    private static final String PIN_BLOCK = "0412AC89ABCDEF67";

    @Test
    void transactionRequest_toString_masksCardData() {
        TransactionRequest request = new TransactionRequest(new BigDecimal("10.00"), ProductType.CREDIT_A_VISTA, 1,
                "SN-1", null, "MANUAL", "VISA", "JOAO DA SILVA", PAN, "12/30", CVV, null, null, PIN_BLOCK);

        String text = request.toString();

        assertThat(text).doesNotContain(PAN).doesNotContain(CVV).doesNotContain(PIN_BLOCK)
                .contains("411111******1111");
    }

    @Test
    void authorizationRequest_toString_hidesPanPinBlockAndHolder() {
        Authorization.Request request = Authorization.Request.builder()
                .id(UUID.randomUUID()).terminalId("SN-1").amount(new BigDecimal("10.00"))
                .pan(PAN).panMasked("411111******1111").pinBlock(PIN_BLOCK).cardHolderName("JOAO DA SILVA")
                .build();

        String text = request.toString();

        assertThat(text).doesNotContain(PAN).doesNotContain(PIN_BLOCK).doesNotContain("JOAO DA SILVA")
                .contains("411111******1111");
    }
}
