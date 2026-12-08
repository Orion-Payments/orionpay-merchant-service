package orionpay.merchant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * O portal do lojista mostra "Bem-vindo de volta, {nome}" e o cartão do lojista na barra lateral com o nome que vem
 * no login (campo merchantName). O backend não mandava o nome em lugar nenhum: o portal ficava sem identificar quem
 * estava logado (07/12/2026). Fluxo real: cadastro, login e /api/auth/me pela API, com Postgres de verdade.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
class LoggedMerchantNameIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withInitScript("init-test-db.sql");

    @Container
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3-management-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.rabbitmq.host", rabbitmq::getHost);
        registry.add("spring.rabbitmq.port", rabbitmq::getAmqpPort);
        registry.add("spring.rabbitmq.username", rabbitmq::getAdminUsername);
        registry.add("spring.rabbitmq.password", rabbitmq::getAdminPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
    }

    private final ObjectMapper json = new ObjectMapper();

    @Autowired
    private TestRestTemplate http;

    @Test
    void loginAndMe_returnTheLoggedMerchantName() throws Exception {
        String email = "lojista-" + UUID.randomUUID() + "@orionpay.test";
        register(email, "Padaria Estrela do Norte");

        JsonNode login = post("/api/auth/login", Map.of("email", email, "password", "senha@12345"));
        assertThat(login.path("merchantName").asText(null)).isEqualTo("Padaria Estrela do Norte");

        // /me (usado pelo portal para reconstruir a sessão) também identifica o lojista pelo nome
        HttpHeaders auth = new HttpHeaders();
        auth.setBearerAuth(login.path("accessToken").asText());
        ResponseEntity<String> me = http.exchange("/api/auth/me", HttpMethod.GET, new HttpEntity<>(auth), String.class);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json.readTree(me.getBody()).path("merchantName").asText(null)).isEqualTo("Padaria Estrela do Norte");

        // refresh renova a sessão sem perder o nome
        JsonNode refreshed = post("/api/auth/refresh", Map.of("refreshToken", login.path("refreshToken").asText()));
        assertThat(refreshed.path("merchantName").asText(null)).isEqualTo("Padaria Estrela do Norte");
    }

    private void register(String email, String name) {
        String document = String.format("%014d", ThreadLocalRandom.current().nextLong(100_000_000_000_000L));
        Map<String, Object> body = Map.ofEntries(
                Map.entry("name", name), Map.entry("document", document), Map.entry("email", email),
                Map.entry("password", "senha@12345"), Map.entry("zipCode", "01310100"), Map.entry("street", "Av. Paulista"),
                Map.entry("number", "1000"), Map.entry("neighborhood", "Bela Vista"), Map.entry("city", "São Paulo"),
                Map.entry("state", "SP"), Map.entry("bankCode", "001"), Map.entry("branch", "1234"),
                Map.entry("account", "56789"), Map.entry("accountDigit", "0"), Map.entry("accountType", "CHECKING"));
        ResponseEntity<String> res = http.postForEntity("/api/auth/register", new HttpEntity<>(body, jsonHeaders()), String.class);
        assertThat(res.getStatusCode()).as("cadastro: %s", res.getBody()).isEqualTo(HttpStatus.CREATED);
    }

    private JsonNode post(String path, Map<String, Object> body) throws Exception {
        ResponseEntity<String> res = http.postForEntity(path, new HttpEntity<>(body, jsonHeaders()), String.class);
        assertThat(res.getStatusCode()).as("%s: %s", path, res.getBody()).isEqualTo(HttpStatus.OK);
        return json.readTree(res.getBody());
    }

    private static HttpHeaders jsonHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }
}
