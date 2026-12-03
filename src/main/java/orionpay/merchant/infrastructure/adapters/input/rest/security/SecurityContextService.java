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
     * Garante que o usuário autenticado pode operar sobre o lojista {@code merchantId}
     * recebido na URL (SEC-03). ROLE_ADMIN acessa qualquer lojista; os demais só o próprio.
     *
     * @throws ForbiddenException se o lojista do token for diferente do solicitado
     */
    public void assertCanAccessMerchant(UUID merchantId) {
        AuthenticatedUser user = getCurrentUser();
        if (user.getRole() == UserRole.ROLE_ADMIN) {
            return;
        }
        if (user.getMerchantId() == null || !user.getMerchantId().equals(merchantId)) {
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
