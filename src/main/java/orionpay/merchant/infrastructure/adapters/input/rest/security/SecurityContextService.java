package orionpay.merchant.infrastructure.adapters.input.rest.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import orionpay.merchant.config.AuthenticatedUser;
import orionpay.merchant.domain.excepion.DomainException;
import orionpay.merchant.domain.excepion.ForbiddenException;
import orionpay.merchant.domain.model.enums.UserRole;

import java.util.UUID;

@Service
public class SecurityContextService {

    public UUID getCurrentMerchantId() {
        UUID merchantId = getCurrentUser().getMerchantId();
        if (merchantId == null) {
            throw new DomainException("Usuário autenticado não possui um Merchant ID vinculado.", "SECURITY_ERROR");
        }
        return merchantId;
    }

    /**
     * Garante que o {@code merchantId} recebido na URL é o lojista do token (SEC-03).
     * Só ROLE_MERCHANT opera aqui; o admin não acessa o app do lojista (usa o backoffice).
     * O SecurityConfig já barra outros perfis em /api/v1/**; esta checagem é a segunda camada.
     *
     * @throws ForbiddenException se o usuário não for lojista ou o lojista for outro
     */
    public void assertCanAccessMerchant(UUID merchantId) {
        AuthenticatedUser user = getCurrentUser();
        if (user.getRole() != UserRole.ROLE_MERCHANT
                || user.getMerchantId() == null
                || !user.getMerchantId().equals(merchantId)) {
            throw new ForbiddenException("Acesso negado aos dados de outro lojista.");
        }
    }

    private AuthenticatedUser getCurrentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
            return user;
        }
        throw new DomainException("Não foi possível recuperar o contexto de autenticação.", "UNAUTHORIZED");
    }
}
