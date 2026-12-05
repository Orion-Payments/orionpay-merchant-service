package orionpay.merchant.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-07: o JWT secret não tem valor padrão. Sem JWT_SECRET (ou com um segredo fraco) a aplicação não sobe;
 * antes subia com o segredo padrão que estava commitado (público no histórico do git).
 */
class JwtSecretRequiredTest {

    @Configuration
    @EnableConfigurationProperties(JwtProperties.class)
    static class Config {}

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class)
            .withPropertyValues("jwt.access-token-expiration-minutes=60", "jwt.refresh-token-expiration-days=7");

    @Test
    void withoutJwtSecret_applicationDoesNotStart() {
        // como no application.yml: jwt.secret=${JWT_SECRET}, sem a variável definida
        runner.withPropertyValues("jwt.secret=${JWT_SECRET_INEXISTENTE_NO_TESTE}")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("JWT_SECRET");
                });
    }

    @Test
    void blankJwtSecret_applicationDoesNotStart() {
        runner.withPropertyValues("jwt.secret=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shortJwtSecret_applicationDoesNotStart() {
        runner.withPropertyValues("jwt.secret=curto-demais-para-hs256")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("32 bytes");
                });
    }

    @Test
    void strongJwtSecret_applicationStarts() {
        runner.withPropertyValues("jwt.secret=0123456789abcdef0123456789abcdef-segredo-de-teste")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
