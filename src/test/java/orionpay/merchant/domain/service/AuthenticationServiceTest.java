package orionpay.merchant.domain.service;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import orionpay.merchant.config.AuthenticatedUser;
import orionpay.merchant.config.JpaUserDetailsService;
import orionpay.merchant.config.JwtProperties;
import orionpay.merchant.config.JwtService;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.model.enums.UserRole;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.LoginRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.RefreshTokenRequest;
import orionpay.merchant.infrastructure.adapters.input.rest.dto.TokenResponse;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.AuthUserEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.MerchantEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.RefreshTokenEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaAuthUserRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaMerchantRepository;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.JpaRefreshTokenRepository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthenticationServiceTest {

    @Mock private AuthenticationManager authenticationManager;
    @Mock private JpaUserDetailsService userDetailsService;
    @Mock private JwtService jwtService;
    @Mock private JwtProperties jwtProperties;
    @Mock private JpaAuthUserRepository authUserRepository;
    @Mock private JpaRefreshTokenRepository refreshTokenRepository;
    @Mock private JpaMerchantRepository merchantRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private AuditLogService auditLogService;
    @Mock private HttpServletRequest httpRequest;

    @InjectMocks
    private AuthenticationService service;

    private UUID merchantId;
    private AuthenticatedUser authUser;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        AuthUserEntity userEntity = new AuthUserEntity();
        userEntity.setId(UUID.randomUUID());
        userEntity.setEmail("test@test.com");
        userEntity.setPasswordHash("pass");
        userEntity.setRole(UserRole.ROLE_MERCHANT);
        userEntity.setMerchantId(merchantId);
        userEntity.setEnabled(true);
        authUser = new AuthenticatedUser(userEntity);
    }

    @Test
    void registerMerchantUser_ShouldCreateUser_WhenEmailIsNew() {
        when(authUserRepository.existsByEmailIgnoreCase("test@test.com")).thenReturn(false);
        when(passwordEncoder.encode("rawPass")).thenReturn("encodedPass");

        service.registerMerchantUser("test@test.com", "rawPass", merchantId);

        verify(authUserRepository).save(any(AuthUserEntity.class));
    }

    @Test
    void registerMerchantUser_ShouldThrowDomainException_WhenEmailExists() {
        when(authUserRepository.existsByEmailIgnoreCase("test@test.com")).thenReturn(true);

        assertThrows(DomainException.class, () -> service.registerMerchantUser("test@test.com", "rawPass", merchantId));
    }

    @Test
    void login_ShouldReturnTokenResponse_WhenCredentialsAreValid() {
        LoginRequest request = new LoginRequest("test@test.com", "pass");
        when(httpRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        
        when(userDetailsService.loadUserByUsername("test@test.com")).thenReturn(authUser);
        when(jwtService.generateAccessToken(authUser)).thenReturn("access-token");
        when(jwtService.generateRefreshToken(authUser)).thenReturn("refresh-token");
        when(jwtProperties.accessTokenExpirationMinutes()).thenReturn(60L);
        when(jwtProperties.refreshTokenExpirationDays()).thenReturn(7L);
        when(refreshTokenRepository.findByUserIdAndRevokedFalse(authUser.getUserId())).thenReturn(List.of());

        TokenResponse response = service.login(request, httpRequest);

        assertThat(response.accessToken()).isEqualTo("access-token");
        verify(authenticationManager).authenticate(any(UsernamePasswordAuthenticationToken.class));
        verify(auditLogService).logLoginAttempt(eq("test@test.com"), eq("LOGIN_SUCCESS"), anyString(), eq("127.0.0.1"));
    }

    // ---------------------------------------------------------------- nome do lojista na sessão (portal e app mostram quem está logado)

    @Test
    void login_ShouldReturnMerchantName_SoThePortalCanShowWhoIsLoggedIn() {
        // Given: lojista "Atacado Orion LTDA" com credenciais válidas
        stubSuccessfulLogin();
        MerchantEntity merchant = new MerchantEntity();
        merchant.setId(merchantId);
        merchant.setLegalName("Atacado Orion LTDA");
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));

        // When
        TokenResponse response = service.login(new LoginRequest("test@test.com", "pass"), httpRequest);

        // Then
        assertThat(response.merchantName()).isEqualTo("Atacado Orion LTDA");
        assertThat(response.merchantId()).isEqualTo(merchantId);
    }

    @Test
    void login_ShouldStillSucceedWithoutName_WhenMerchantRecordIsMissing() {
        // Given: usuário aponta para um lojista que não está no cadastro (o nome é só exibição, não pode barrar o login)
        stubSuccessfulLogin();
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.empty());

        // When
        TokenResponse response = service.login(new LoginRequest("test@test.com", "pass"), httpRequest);

        // Then
        assertThat(response.accessToken()).isEqualTo("access-token");
        assertThat(response.merchantName()).isNull();
    }

    private void stubSuccessfulLogin() {
        when(httpRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(userDetailsService.loadUserByUsername("test@test.com")).thenReturn(authUser);
        when(jwtService.generateAccessToken(authUser)).thenReturn("access-token");
        when(jwtService.generateRefreshToken(authUser)).thenReturn("refresh-token");
        when(jwtProperties.accessTokenExpirationMinutes()).thenReturn(60L);
        when(jwtProperties.refreshTokenExpirationDays()).thenReturn(7L);
        when(refreshTokenRepository.findByUserIdAndRevokedFalse(authUser.getUserId())).thenReturn(List.of());
    }

    @Test
    void login_ShouldThrowBadCredentialsAndAudit_WhenFails() {
        LoginRequest request = new LoginRequest("test@test.com", "pass");
        when(httpRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("Bad"));

        assertThrows(BadCredentialsException.class, () -> service.login(request, httpRequest));
        verify(auditLogService).logLoginAttempt(eq("test@test.com"), eq("LOGIN_FAILURE"), anyString(), eq("127.0.0.1"));
    }

    // ---------------------------------------------------------------- admin não acessa o app do lojista (usa o backoffice)

    @Test
    void shouldRejectLoginWithGenericError_WhenUserIsAdmin() {
        // Given: credenciais válidas de um admin
        AuthenticatedUser admin = adminUser();
        LoginRequest request = new LoginRequest("admin@orionpay.com.br", "senha-correta");
        when(httpRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(userDetailsService.loadUserByUsername("admin@orionpay.com.br")).thenReturn(admin);

        // When
        BadCredentialsException ex = assertThrows(BadCredentialsException.class, () -> service.login(request, httpRequest));

        // Then: mesma mensagem de senha errada (não revela que a conta existe), sem emitir tokens
        assertThat(ex.getMessage()).isEqualTo("Bad credentials");
        verify(jwtService, never()).generateAccessToken(any());
        verify(jwtService, never()).generateRefreshToken(any());
        verify(refreshTokenRepository, never()).save(any());
        verify(auditLogService).logLoginAttempt(eq("admin@orionpay.com.br"), eq("LOGIN_DENIED"), anyString(), eq("127.0.0.1"));
    }

    @Test
    void shouldRejectRefresh_WhenRefreshTokenBelongsToAdmin() {
        // Given: refresh token de admin emitido antes do bloqueio
        AuthenticatedUser admin = adminUser();
        RefreshTokenEntity stored = new RefreshTokenEntity();
        stored.setToken("admin-refresh");
        stored.setUserId(admin.getUserId());
        stored.setRevoked(false);
        stored.setExpiresAt(LocalDateTime.now().plusDays(1));
        AuthUserEntity adminEntity = new AuthUserEntity();
        adminEntity.setId(admin.getUserId());
        adminEntity.setEmail(admin.getUsername());
        when(refreshTokenRepository.findByToken("admin-refresh")).thenReturn(Optional.of(stored));
        when(authUserRepository.findById(admin.getUserId())).thenReturn(Optional.of(adminEntity));
        when(userDetailsService.loadUserByUsername(admin.getUsername())).thenReturn(admin);
        when(jwtService.isTokenValid("admin-refresh", admin, "refresh")).thenReturn(true); // token íntegro: só o perfil barra

        // When / Then
        assertThrows(BadCredentialsException.class, () -> service.refresh(new RefreshTokenRequest("admin-refresh")));
        verify(jwtService, never()).generateAccessToken(any());
    }

    private AuthenticatedUser adminUser() {
        AuthUserEntity entity = new AuthUserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail("admin@orionpay.com.br");
        entity.setPasswordHash("hash");
        entity.setRole(UserRole.ROLE_ADMIN);
        entity.setEnabled(true);
        return new AuthenticatedUser(entity);
    }
}
