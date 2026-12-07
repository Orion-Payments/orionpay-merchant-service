package orionpay.merchant;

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
 * Rota inexistente com token válido respondia 401 "Não autenticado": o Spring desvia o 404 para /error e o /error
 * exigia login. O portal do lojista entendia como sessão inválida e voltava para o login (laço login -> dashboard ->
 * login, 07/12/2026). Servidor real porque o defeito está no despacho de erro do container (o MockMvc não passa por
 * /error).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
class UnknownRouteIT {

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

    @Autowired
    private TestRestTemplate http;

    @Test
    void unknownRouteWithValidToken_returns404_notUnauthorized() {
        String token = registerAndLogin();

        ResponseEntity<String> unknown = get("/api/v1/rota-que-nao-existe", token);
        ResponseEntity<String> known = get("/api/v1/terminals", token);

        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(known.getStatusCode()).isEqualTo(HttpStatus.OK); // o mesmo token vale nas rotas que existem
    }

    @Test
    void unknownRouteWithoutToken_stillReturns401() {
        // Sem token continua 401: não revela quais rotas existem para quem não está autenticado
        assertThat(get("/api/v1/rota-que-nao-existe", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private ResponseEntity<String> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    private String registerAndLogin() {
        String email = "lojista-" + UUID.randomUUID() + "@orionpay.test";
        String document = String.format("%014d", ThreadLocalRandom.current().nextLong(100_000_000_000_000L));
        HttpHeaders json = new HttpHeaders();
        json.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> register = Map.ofEntries(
                Map.entry("name", "Lojista Teste"), Map.entry("document", document), Map.entry("email", email),
                Map.entry("password", "senha@12345"), Map.entry("zipCode", "01310100"), Map.entry("street", "Av. Paulista"),
                Map.entry("number", "1000"), Map.entry("neighborhood", "Bela Vista"), Map.entry("city", "São Paulo"),
                Map.entry("state", "SP"), Map.entry("bankCode", "001"), Map.entry("branch", "1234"),
                Map.entry("account", "56789"), Map.entry("accountDigit", "0"), Map.entry("accountType", "CHECKING"));
        assertThat(http.postForEntity("/api/auth/register", new HttpEntity<>(register, json), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<String> login = http.postForEntity("/api/auth/login",
                new HttpEntity<>(Map.of("email", email, "password", "senha@12345"), json), String.class);
        assertThat(login.getStatusCode()).as("login: %s", login.getBody()).isEqualTo(HttpStatus.OK);
        try {
            return (String) new com.fasterxml.jackson.databind.ObjectMapper().readValue(login.getBody(), Map.class).get("accessToken");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
