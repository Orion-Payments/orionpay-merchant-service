package orionpay.merchant.infrastructure.adapters.input.rest.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import orionpay.merchant.config.AuthenticatedUser;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.config.JpaUserDetailsService;
import orionpay.merchant.config.JwtAuthenticationFilter;
import orionpay.merchant.config.JwtService;
import orionpay.merchant.config.SecurityConfig;
import orionpay.merchant.domain.excepion.SettlementNotFoundException;
import orionpay.merchant.domain.model.enums.UserRole;
import orionpay.merchant.domain.service.AnticipationService;
import orionpay.merchant.domain.service.AuthorizeTransactionUseCase;
import orionpay.merchant.domain.service.GetTransactionExtratoUseCase;
import orionpay.merchant.domain.service.RefundTransactionUseCase;
import orionpay.merchant.domain.service.AuthenticationService;
import orionpay.merchant.domain.service.RegisterMerchantUseCase;
import orionpay.merchant.domain.service.FinancialAgendaService;
import orionpay.merchant.domain.service.GetDashboardSummaryUseCase;
import orionpay.merchant.domain.service.GetPayoutHistoryUseCase;
import orionpay.merchant.domain.service.PrepaymentUseCase;
import orionpay.merchant.domain.service.WithdrawMoneyUseCase;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.WithdrawRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.SettlementDetailResponse;
import orionpay.merchant.infrastructure.adapters.input.rest.security.SecurityContextService;
import orionpay.merchant.infrastructure.adapters.output.email.SendEmailReceiptUseCase;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.AuthUserEntity;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Isolamento entre lojistas (SEC-01 e SEC-03 do docs/BACKLOG.md).
 * Usa a cadeia de segurança real: o token é gerado pelo JwtService e validado pelo
 * JwtAuthenticationFilter. Só os casos de uso e o carregamento do usuário são mockados.
 */
@WebMvcTest(
        controllers = {
                WithdrawController.class,
                AnticipationController.class,
                FinancialAgendaController.class,
                DashboardController.class,
                AuthController.class,
                TransactionEmailController.class,
                TransactionController.class,
                TerminalController.class
        },
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = JpaConfig.class)
)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, SecurityContextService.class})
class MerchantOwnershipSecurityTest {

    private static final UUID MERCHANT_A = UUID.fromString("aaaaaaaa-0000-0000-0000-00000000000a");
    private static final UUID MERCHANT_B = UUID.fromString("bbbbbbbb-0000-0000-0000-00000000000b");

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;

    @MockitoBean private JpaUserDetailsService userDetailsService;
    @MockitoBean private WithdrawMoneyUseCase withdrawUseCase;
    @MockitoBean private GetPayoutHistoryUseCase getPayoutHistoryUseCase;
    @MockitoBean private AnticipationService anticipationService;
    @MockitoBean private PrepaymentUseCase prepaymentUseCase;
    @MockitoBean private FinancialAgendaService financialAgendaService;
    @MockitoBean private GetDashboardSummaryUseCase dashboardUseCase;
    @MockitoBean private AuthenticationService authenticationService;
    @MockitoBean private RegisterMerchantUseCase registerMerchantUseCase;
    @MockitoBean private SendEmailReceiptUseCase sendEmailReceiptUseCase;
    @MockitoBean private AuthorizeTransactionUseCase authorizeTransactionUseCase;
    @MockitoBean private GetTransactionExtratoUseCase getTransactionExtratoUseCase;
    @MockitoBean private RefundTransactionUseCase refundTransactionUseCase;
    @MockitoBean private orionpay.merchant.domain.service.ListMerchantTerminalsUseCase listMerchantTerminalsUseCase;
    @MockitoBean private orionpay.merchant.domain.service.ManageMerchantTerminalsUseCase manageMerchantTerminalsUseCase;
    @MockitoBean private orionpay.merchant.domain.service.GetTransactionDetailUseCase getTransactionDetailUseCase;
    @MockitoBean private orionpay.merchant.infrastructure.adapters.output.ratelimit.ReceiptRateLimiter receiptRateLimiter;

    private String tokenMerchantA;
    private String tokenAdmin;

    @BeforeEach
    void setUp() {
        tokenMerchantA = tokenFor("lojista-a@orionpay.com", UserRole.ROLE_MERCHANT, MERCHANT_A);
        tokenAdmin = tokenFor("admin@orionpay.com", UserRole.ROLE_ADMIN, null);
        // SEC-05: estes testes são de dono, não de limite; o limite tem teste próprio
        org.mockito.Mockito.when(receiptRateLimiter.tryAcquire(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
    }

    // ---------------------------------------------------------------- SEC-01: saque

    @Test
    void shouldDebitAuthenticatedMerchant_WhenWithdrawBodyContainsAnotherMerchantId() throws Exception {
        // Given: lojista A autenticado envia o id de B no corpo
        String body = """
                {"merchantId":"%s","amount":100.00,"pixKey":"pix-key-a"}
                """.formatted(MERCHANT_B);

        // When
        mockMvc.perform(post("/api/v1/merchants/withdrawals")
                        .header("Authorization", bearer(tokenMerchantA))
                        .header("X-Idempotency-Key", "idem-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        // Then: o saque é feito para A, nunca para B
        verify(withdrawUseCase).execute(eq(MERCHANT_A), any(WithdrawRequest.class), eq("idem-1"));
        verify(withdrawUseCase, never()).execute(eq(MERCHANT_B), any(), any());
    }

    @Test
    void shouldReturnBadRequest_WhenWithdrawAmountIsMissing() throws Exception {
        // Given: @Valid passou a valer no corpo do saque
        String body = """
                {"pixKey":"pix-key-a"}
                """;

        // When / Then
        mockMvc.perform(post("/api/v1/merchants/withdrawals")
                        .header("Authorization", bearer(tokenMerchantA))
                        .header("X-Idempotency-Key", "idem-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        verify(withdrawUseCase, never()).execute(any(), any(), any());
    }

    // ---------------------------------------------------------------- SEC-03: {id} na URL

    @Test
    void shouldReturnForbidden_WhenMerchantListsAnotherMerchantAnticipation() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/merchants/{id}/anticipation/available", MERCHANT_B)
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isForbidden());

        verify(anticipationService, never()).getAvailableSettlements(any());
    }

    @Test
    void shouldReturnForbidden_WhenMerchantReadsAnotherMerchantAnticipationPricing() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/merchants/{id}/anticipation/pricing", MERCHANT_B)
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isForbidden());

        verify(anticipationService, never()).getAnticipationFee(any());
    }

    @Test
    void shouldReturnForbidden_WhenMerchantExecutesAnticipationForAnotherMerchant() throws Exception {
        // Given
        String body = """
                {"settlementIds":["%s"]}
                """.formatted(UUID.randomUUID());

        // When / Then
        mockMvc.perform(post("/api/v1/merchants/{id}/anticipation/execute", MERCHANT_B)
                        .header("Authorization", bearer(tokenMerchantA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        verify(prepaymentUseCase, never()).execute(any(), any());
    }

    @Test
    void shouldReturnForbidden_WhenMerchantReadsAnotherMerchantAgenda() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/merchants/{id}/agenda", MERCHANT_B)
                        .param("year", "2026")
                        .param("month", "9")
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isForbidden());

        verify(financialAgendaService, never()).getAgenda(any(), anyInt(), anyInt(), anyInt(), anyInt(), any());
    }

    @Test
    void shouldReturnNotFound_WhenRebuildSummaryIsCalled() throws Exception {
        // rebuild-summary foi removido: manutenção passa a ser feita pelo backoffice
        mockMvc.perform(post("/api/v1/dashboard/{merchantId}/rebuild-summary", MERCHANT_A)
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- SEC-04: detalhe de liquidação

    @Test
    void shouldReturnNotFound_WhenMerchantReadsAnotherMerchantSettlementDetail() throws Exception {
        // Given: a liquidação pertence a B; a busca filtrada pelo lojista A não a encontra
        UUID settlementOfB = UUID.randomUUID();
        when(financialAgendaService.getSettlementDetail(MERCHANT_A, settlementOfB))
                .thenThrow(new SettlementNotFoundException(settlementOfB));

        // When / Then: lojista A não pode ver (404, sem revelar que existe)
        mockMvc.perform(get("/api/v1/merchants/agenda/{settlementId}/detail", settlementOfB)
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isNotFound());

        verify(financialAgendaService, never()).getSettlementDetail(eq(MERCHANT_B), any());
    }

    @Test
    void shouldReturnOk_WhenMerchantReadsOwnSettlementDetail() throws Exception {
        // Given
        UUID settlementOfA = UUID.randomUUID();
        when(financialAgendaService.getSettlementDetail(MERCHANT_A, settlementOfA))
                .thenReturn(SettlementDetailResponse.builder().idExt(settlementOfA).build());

        // When / Then
        mockMvc.perform(get("/api/v1/merchants/agenda/{settlementId}/detail", settlementOfA)
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- SEC-05: envio de comprovante

    @Test
    void shouldUseTokenMerchant_WhenSendEmailHeaderPointsToAnotherMerchant() throws Exception {
        // Given: lojista A tenta se passar por B via header
        UUID transactionId = UUID.randomUUID();

        // When
        mockMvc.perform(post("/api/v1/transactions/{transactionId}/send-email", transactionId)
                        .header("Authorization", bearer(tokenMerchantA))
                        .header("X-Merchant-Id", MERCHANT_B.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"cliente@exemplo.com\"}"))
                .andExpect(status().isAccepted());

        // Then
        verify(sendEmailReceiptUseCase).execute(transactionId, MERCHANT_A, "cliente@exemplo.com");
        verify(sendEmailReceiptUseCase, never()).execute(any(), eq(MERCHANT_B), any());
    }

    @Test
    void shouldAcceptSendEmail_WhenNoMerchantHeader() throws Exception {
        // When / Then: o header deixa de existir; o lojista vem do token
        UUID transactionId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/transactions/{transactionId}/send-email", transactionId)
                        .header("Authorization", bearer(tokenMerchantA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"cliente@exemplo.com\"}"))
                .andExpect(status().isAccepted());

        verify(sendEmailReceiptUseCase).execute(transactionId, MERCHANT_A, "cliente@exemplo.com");
    }

    @Test
    void shouldReturnBadRequest_WhenSendEmailAddressIsInvalid() throws Exception {
        // When / Then
        mockMvc.perform(post("/api/v1/transactions/{transactionId}/send-email", UUID.randomUUID())
                        .header("Authorization", bearer(tokenMerchantA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nao-e-email\"}"))
                .andExpect(status().isBadRequest());

        verify(sendEmailReceiptUseCase, never()).execute(any(), any(), any());
    }

    // ---------------------------------------------------------------- SEC-02: autorização de transação

    @Test
    void shouldAuthorizeForTokenMerchant_WhenBodyContainsAnotherMerchantId() throws Exception {
        // Given: o terminal do lojista A envia o id de B no corpo
        String body = """
                {"merchantId":"%s","amount":10.00,"productType":"CREDIT_A_VISTA","installments":1,
                 "terminalSn":"SN-A","entryMode":"MANUAL","cardBrand":"VISA","cardHolderName":"CLIENTE",
                 "cardNumber":"4111111111111111","expirationDate":"12/30","cvv":"123"}
                """.formatted(MERCHANT_B);

        // When
        mockMvc.perform(post("/api/v1/transactions/authorize")
                        .header("Authorization", bearer(tokenMerchantA))
                        .header("X-Idempotency-Key", "idem-auth-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        // Then: a venda é autorizada para A, nunca para B
        verify(authorizeTransactionUseCase).execute(eq(MERCHANT_A), any(), eq("idem-auth-1"));
        verify(authorizeTransactionUseCase, never()).execute(eq(MERCHANT_B), any(), any());
    }

    // ---------------------------------------------------------------- acesso legítimo continua funcionando

    @Test
    void shouldReturnOk_WhenMerchantAccessesOwnAnticipation() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/merchants/{id}/anticipation/available", MERCHANT_A)
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isOk());

        verify(anticipationService).getAvailableSettlements(MERCHANT_A);
    }

    @Test
    void shouldReturnOk_WhenMerchantAccessesOwnAgenda() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/merchants/{id}/agenda", MERCHANT_A)
                        .param("year", "2026")
                        .param("month", "9")
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isOk());

        verify(financialAgendaService).getAgenda(eq(MERCHANT_A), eq(2026), eq(9), eq(0), eq(10), any());
    }

    // ---------------------------------------------------------------- admin não acessa o app do lojista (usa o backoffice)

    @Test
    void shouldReturnForbidden_WhenAdminAccessesMerchantAnticipation() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/merchants/{id}/anticipation/available", MERCHANT_B)
                        .header("Authorization", bearer(tokenAdmin)))
                .andExpect(status().isForbidden());

        verify(anticipationService, never()).getAvailableSettlements(any());
    }

    @Test
    void shouldReturnForbidden_WhenAdminReadsMerchantDashboard() throws Exception {
        // When / Then
        mockMvc.perform(get("/api/v1/dashboard/{merchantId}/summary", MERCHANT_B)
                        .header("Authorization", bearer(tokenAdmin)))
                .andExpect(status().isForbidden());

        verify(dashboardUseCase, never()).execute(any(), any());
    }

    @Test
    void shouldReturnForbidden_WhenAdminRequestsWithdraw() throws Exception {
        // Given
        String body = """
                {"amount":100.00,"pixKey":"pix-key"}
                """;

        // When / Then: endpoint sem {id} na URL, que usa o lojista do token
        mockMvc.perform(post("/api/v1/merchants/withdrawals")
                        .header("Authorization", bearer(tokenAdmin))
                        .header("X-Idempotency-Key", "idem-admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());

        verify(withdrawUseCase, never()).execute(any(), any(), any());
    }

    @Test
    void shouldReturnForbidden_WhenAdminTokenCallsMe() throws Exception {
        // token de admin emitido antes do bloqueio do login não abre nada no serviço
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", bearer(tokenAdmin)))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldReturnOk_WhenMerchantCallsMe() throws Exception {
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- terminais do lojista

    @Test
    void shouldListOnlyAuthenticatedMerchantTerminals_WhenAnotherMerchantIdIsSent() throws Exception {
        // Given: lojista A autenticado tenta pedir os terminais de B pela query string
        when(listMerchantTerminalsUseCase.execute(MERCHANT_A)).thenReturn(java.util.List.of(
                orionpay.merchant.domain.model.Terminal.restore(UUID.randomUUID(), "POS-A-01", "SoftPOS", MERCHANT_A,
                        orionpay.merchant.domain.model.enums.TerminalStatus.ACTIVE)));

        // When / Then: a resposta traz só o terminal de A
        mockMvc.perform(get("/api/v1/terminals").param("merchantId", MERCHANT_B.toString())
                        .header("Authorization", bearer(tokenMerchantA)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].serialNumber").value("POS-A-01"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].status").value("ACTIVE"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].merchantId").doesNotExist());
        verify(listMerchantTerminalsUseCase).execute(MERCHANT_A);
        verify(listMerchantTerminalsUseCase, never()).execute(MERCHANT_B);
    }

    @Test
    void shouldReturnForbidden_WhenAdminListsTerminals() throws Exception {
        // Admin não usa este serviço (opera pelo backoffice)
        mockMvc.perform(get("/api/v1/terminals").header("Authorization", bearer(tokenAdmin)))
                .andExpect(status().isForbidden());
        verify(listMerchantTerminalsUseCase, never()).execute(any());
    }

    @Test
    void shouldReturnUnauthorized_WhenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/merchants/{id}/anticipation/available", MERCHANT_A))
                .andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- helpers

    private String tokenFor(String email, UserRole role, UUID merchantId) {
        AuthUserEntity entity = new AuthUserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(email);
        entity.setPasswordHash("hash");
        entity.setRole(role);
        entity.setMerchantId(merchantId);
        entity.setEnabled(true);
        entity.setCreatedAt(LocalDateTime.now());
        AuthenticatedUser user = new AuthenticatedUser(entity);

        when(userDetailsService.loadUserByUsername(email)).thenReturn(user);
        return jwtService.generateAccessToken(user);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }
}
