package orionpay.merchant.security;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-06: o canal gRPC com o switch usa TLS em todos os profiles, exceto o local; endereço e certificado vêm do
 * ambiente (nada de IP fixo no código).
 */
class GrpcChannelConfigTest {

    private static final String PREFIX = "grpc.client.adquiring-switch-service.";

    private static Object property(String file, String key) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
        return sources.get(0).getProperty(PREFIX + key);
    }

    @Test
    void defaultProfile_usesTls_withAddressAndCertificateFromEnvironment() throws IOException {
        assertThat(property("application.yml", "negotiation-type")).hasToString("TLS");
        assertThat(property("application.yml", "address")).asString().startsWith("${SWITCH_GRPC_ADDRESS");
        assertThat(property("application.yml", "security.trust-cert-collection")).asString().startsWith("${SWITCH_GRPC_TRUST_CERT");
    }

    @Test
    void localProfile_staysPlaintext() throws IOException {
        assertThat(property("application-local.yml", "negotiation-type")).hasToString("plaintext");
    }
}
