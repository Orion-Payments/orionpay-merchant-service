package orionpay.merchant.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;

/**
 * SEC-07: o segredo do JWT vem só do ambiente (JWT_SECRET), sem valor padrão no código. A validação fica aqui porque
 * o Spring, ao preencher este record, deixa um placeholder não resolvido como texto literal ("${JWT_SECRET}"): sem
 * ela a aplicação subiria assinando tokens com essa string.
 */
@ConfigurationProperties(prefix = "jwt")
public record JwtProperties(
        String secret,
        long accessTokenExpirationMinutes,
        long refreshTokenExpirationDays
) {
    /** HS256 exige chave de pelo menos 256 bits. */
    static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        if (secret == null || secret.isBlank() || secret.contains("${")) {
            throw new IllegalStateException("JWT_SECRET não definido. Defina a variável de ambiente JWT_SECRET "
                    + "(pelo menos " + MIN_SECRET_BYTES + " bytes; ex.: openssl rand -base64 48).");
        }
        if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET fraco: precisa de pelo menos " + MIN_SECRET_BYTES
                    + " bytes (256 bits, exigência do HS256).");
        }
    }
}
