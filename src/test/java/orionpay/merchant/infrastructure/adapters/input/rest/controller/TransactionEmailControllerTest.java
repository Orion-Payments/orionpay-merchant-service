package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.test.web.servlet.MockMvc;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.config.JpaUserDetailsService;
import orionpay.merchant.config.SecurityConfig;
import orionpay.merchant.infrastructure.adapters.output.email.SendEmailReceiptUseCase;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaAuthUserRepository;
import orionpay.merchant.config.JwtAuthenticationFilter;

@WebMvcTest(
        controllers = TransactionEmailController.class,
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {SecurityConfig.class, JpaUserDetailsService.class, JpaConfig.class}
        )
)
@AutoConfigureMockMvc(addFilters = false)
class TransactionEmailControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SendEmailReceiptUseCase sendEmailReceiptUseCase;

    @MockitoBean
    private JpaAuthUserRepository authUserRepository;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService securityContextService;

    @MockitoBean
    private orionpay.merchant.infrastructure.adapters.output.ratelimit.ReceiptRateLimiter receiptRateLimiter;

    @Test
    void loadContext() {
    }

    /** SEC-05: acima do limite de envios (anti-spam) responde 429 e não envia. */
    @Test
    void sendEmail_returns429AndDoesNotSend_whenRateLimitExceeded() throws Exception {
        java.util.UUID merchantId = java.util.UUID.randomUUID();
        java.util.UUID transactionId = java.util.UUID.randomUUID();
        org.mockito.Mockito.when(securityContextService.getCurrentMerchantId()).thenReturn(merchantId);
        org.mockito.Mockito.when(receiptRateLimiter.tryAcquire(merchantId, transactionId)).thenReturn(false);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/transactions/{id}/send-email", transactionId)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"cliente@exemplo.com\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isTooManyRequests());

        org.mockito.Mockito.verifyNoInteractions(sendEmailReceiptUseCase);
    }

    @Test
    void sendEmail_returns202_whenWithinLimit() throws Exception {
        java.util.UUID merchantId = java.util.UUID.randomUUID();
        java.util.UUID transactionId = java.util.UUID.randomUUID();
        org.mockito.Mockito.when(securityContextService.getCurrentMerchantId()).thenReturn(merchantId);
        org.mockito.Mockito.when(receiptRateLimiter.tryAcquire(merchantId, transactionId)).thenReturn(true);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/transactions/{id}/send-email", transactionId)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"cliente@exemplo.com\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isAccepted());

        org.mockito.Mockito.verify(sendEmailReceiptUseCase).execute(transactionId, merchantId, "cliente@exemplo.com");
    }
}
