package orionpay.merchant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Endpoints que o portal do lojista chamava e não existiam (404): detalhe da venda, perfil, taxas, gestão de aceitação
 * e cadastro/bloqueio de terminal (07/12/2026). Pela API, com Postgres real e dois lojistas: cada um só vê e altera o
 * que é dele.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
class PortalEndpointsIT {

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
        // Schema pelas migrations de verdade (inclui a V10, ops.merchant_acceptance, que não tem entidade JPA)
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    private final ObjectMapper json = new ObjectMapper();

    @Autowired private TestRestTemplate http;
    @Autowired private JdbcTemplate jdbc;

    private Session a;
    private Session b;

    @BeforeEach
    void setUp() throws Exception {
        // PATCH precisa de um cliente HTTP que suporte o método (o HttpURLConnection padrão não suporta)
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        a = newMerchant("Mercearia Aurora");
        b = newMerchant("Oficina Boreal");
    }

    // ---------------------------------------------------------------- detalhe da venda (detalhe e comprovante)

    @Test
    void transactionDetail_isVisibleOnlyToItsMerchant() throws Exception {
        UUID tx = insertApprovedSale(a.merchantId, "123456", "A1B2C3");

        JsonNode detail = call(a, HttpMethod.GET, "/api/v1/transactions/" + tx + "/detail", null, HttpStatus.OK);
        assertThat(detail.path("id").asText()).isEqualTo(tx.toString());
        assertThat(detail.path("amount").decimalValue()).isEqualByComparingTo("150.00");
        assertThat(detail.path("netAmount").decimalValue()).isEqualByComparingTo("145.50");
        assertThat(detail.path("nsu").asText()).isEqualTo("123456");
        assertThat(detail.path("authCode").asText()).isEqualTo("A1B2C3");
        assertThat(detail.path("cardBrand").asText()).isEqualTo("VISA");
        assertThat(detail.path("cardLastFour").asText()).isEqualTo("6199");
        assertThat(detail.path("productType").asText()).isEqualTo("CREDIT_A_VISTA");
        assertThat(detail.path("status").asText()).isEqualTo("APPROVED");
        assertThat(detail.has("cardHolderName")).as("o portal não precisa do nome do portador (DB-14)").isFalse();

        call(b, HttpMethod.GET, "/api/v1/transactions/" + tx + "/detail", null, HttpStatus.NOT_FOUND);
    }

    // ---------------------------------------------------------------- perfil do lojista

    @Test
    void merchantProfile_onlyForTheLoggedMerchant() throws Exception {
        JsonNode profile = call(a, HttpMethod.GET, "/api/v1/merchants/" + a.merchantId, null, HttpStatus.OK);
        assertThat(profile.path("merchantId").asText()).isEqualTo(a.merchantId.toString());
        assertThat(profile.path("legalName").asText()).isEqualTo("Mercearia Aurora");
        assertThat(profile.path("document").asText()).isEqualTo(a.document);
        assertThat(profile.path("email").asText()).isEqualTo(a.email);
        assertThat(profile.path("address").path("city").asText()).isEqualTo("São Paulo");
        // conta de destino dos saques: só os últimos dígitos
        assertThat(profile.path("bankAccount").path("bankCode").asText()).isEqualTo("001");
        assertThat(profile.path("bankAccount").path("accountMasked").asText()).isEqualTo("***89-0");

        call(a, HttpMethod.GET, "/api/v1/merchants/" + b.merchantId, null, HttpStatus.FORBIDDEN);
    }

    // ---------------------------------------------------------------- minhas taxas

    @Test
    void pricing_returnsTheMerchantRates() throws Exception {
        jdbc.update("DELETE FROM ops.merchant_pricing WHERE merchant_id = ?", a.merchantId);
        jdbc.update("INSERT INTO ops.merchant_pricing (id, merchant_id, brand, product_type, mdr_percentage, anticipation_fee, effective_date) "
                + "VALUES (?, ?, 'VISA', 'CREDIT_A_VISTA', 3.50, 2.50, CURRENT_DATE)", UUID.randomUUID(), a.merchantId);

        JsonNode pricing = call(a, HttpMethod.GET, "/api/v1/merchants/" + a.merchantId + "/pricing", null, HttpStatus.OK);
        assertThat(pricing.isArray()).isTrue();
        assertThat(pricing).hasSize(1);
        assertThat(pricing.get(0).path("brand").asText()).isEqualTo("VISA");
        assertThat(pricing.get(0).path("productType").asText()).isEqualTo("CREDIT_A_VISTA");
        assertThat(pricing.get(0).path("mdrPercentage").decimalValue()).isEqualByComparingTo("3.50");
        assertThat(pricing.get(0).path("anticipationFee").decimalValue()).isEqualByComparingTo("2.50");
        assertThat(pricing.get(0).path("accepted").asBoolean()).isTrue();

        call(a, HttpMethod.GET, "/api/v1/merchants/" + b.merchantId + "/pricing", null, HttpStatus.FORBIDDEN);
    }

    // ---------------------------------------------------------------- gestão de aceitação

    @Test
    void acceptance_startsAllAccepted_andIsSavedPerProduct() throws Exception {
        JsonNode configs = call(a, HttpMethod.GET, "/api/v1/merchants/" + a.merchantId + "/configs", null, HttpStatus.OK);
        assertThat(configs.path("acceptance")).hasSize(3);
        configs.path("acceptance").forEach(p -> assertThat(p.path("accepted").asBoolean()).isTrue());

        JsonNode saved = call(a, HttpMethod.PATCH, "/api/v1/merchants/" + a.merchantId + "/configs",
                Map.of("acceptance", List.of(Map.of("productType", "DEBIT", "accepted", false))), HttpStatus.OK);
        assertThat(acceptedOf(saved, "DEBIT")).isFalse();
        assertThat(acceptedOf(saved, "CREDIT_A_VISTA")).isTrue();

        // persistido: uma nova leitura devolve o mesmo
        JsonNode again = call(a, HttpMethod.GET, "/api/v1/merchants/" + a.merchantId + "/configs", null, HttpStatus.OK);
        assertThat(acceptedOf(again, "DEBIT")).isFalse();

        // B não lê nem altera a aceitação de A, e a dele continua intacta
        call(b, HttpMethod.PATCH, "/api/v1/merchants/" + a.merchantId + "/configs",
                Map.of("acceptance", List.of(Map.of("productType", "CREDIT_A_VISTA", "accepted", false))), HttpStatus.FORBIDDEN);
        JsonNode ofB = call(b, HttpMethod.GET, "/api/v1/merchants/" + b.merchantId + "/configs", null, HttpStatus.OK);
        assertThat(acceptedOf(ofB, "DEBIT")).isTrue();
    }

    @Test
    void acceptance_rejectsUnknownProduct() throws Exception {
        call(a, HttpMethod.PATCH, "/api/v1/merchants/" + a.merchantId + "/configs",
                Map.of("acceptance", List.of(Map.of("productType", "BOLETO", "accepted", false))), HttpStatus.BAD_REQUEST);
    }

    // ---------------------------------------------------------------- terminais

    @Test
    void terminal_registeredByMerchantIsActiveAndOnlyHis() throws Exception {
        String serial = "SOFTPOS-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        JsonNode created = call(a, HttpMethod.POST, "/api/v1/terminals",
                Map.of("serialNumber", serial, "model", "SoftPOS Android"), HttpStatus.CREATED);
        assertThat(created.path("serialNumber").asText()).isEqualTo(serial);
        assertThat(created.path("status").asText()).isEqualTo("ACTIVE");

        assertThat(serials(call(a, HttpMethod.GET, "/api/v1/terminals", null, HttpStatus.OK))).contains(serial);
        assertThat(serials(call(b, HttpMethod.GET, "/api/v1/terminals", null, HttpStatus.OK))).doesNotContain(serial);

        // serial já em uso (de qualquer lojista) é recusado
        call(b, HttpMethod.POST, "/api/v1/terminals", Map.of("serialNumber", serial, "model", "X"), HttpStatus.CONFLICT);
        call(a, HttpMethod.POST, "/api/v1/terminals", Map.of("serialNumber", " ", "model", "X"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void terminal_toggleSwitchesBetweenActiveAndInactive_onlyForTheOwner() throws Exception {
        String serial = "POS-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String id = call(a, HttpMethod.POST, "/api/v1/terminals",
                Map.of("serialNumber", serial, "model", "Pax A920"), HttpStatus.CREATED).path("id").asText();

        assertThat(call(a, HttpMethod.PATCH, "/api/v1/terminals/" + id + "/toggle-status", null, HttpStatus.OK)
                .path("status").asText()).isEqualTo("INACTIVE");
        assertThat(call(a, HttpMethod.PATCH, "/api/v1/terminals/" + id + "/toggle-status", null, HttpStatus.OK)
                .path("status").asText()).isEqualTo("ACTIVE");

        // B não enxerga o terminal de A
        call(b, HttpMethod.PATCH, "/api/v1/terminals/" + id + "/toggle-status", null, HttpStatus.NOT_FOUND);

        // terminal cancelado não volta pelo portal
        jdbc.update("UPDATE core.terminal SET status = 'TERMINATED' WHERE id = ?::uuid", id);
        call(a, HttpMethod.PATCH, "/api/v1/terminals/" + id + "/toggle-status", null, HttpStatus.CONFLICT);
    }

    // ---------------------------------------------------------------- apoio

    private record Session(UUID merchantId, String token, String email, String document) {}

    private Session newMerchant(String name) throws Exception {
        String email = "lojista-" + UUID.randomUUID() + "@orionpay.test";
        String document = String.format("%014d", ThreadLocalRandom.current().nextLong(100_000_000_000_000L));
        Map<String, Object> body = Map.ofEntries(
                Map.entry("name", name), Map.entry("document", document), Map.entry("email", email),
                Map.entry("password", "senha@12345"), Map.entry("zipCode", "01310100"), Map.entry("street", "Av. Paulista"),
                Map.entry("number", "1000"), Map.entry("neighborhood", "Bela Vista"), Map.entry("city", "São Paulo"),
                Map.entry("state", "SP"), Map.entry("bankCode", "001"), Map.entry("branch", "1234"),
                Map.entry("account", "56789"), Map.entry("accountDigit", "0"), Map.entry("accountType", "CHECKING"));
        ResponseEntity<String> reg = http.postForEntity("/api/auth/register", new HttpEntity<>(body, jsonHeaders()), String.class);
        assertThat(reg.getStatusCode()).as("cadastro: %s", reg.getBody()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<String> login = http.postForEntity("/api/auth/login",
                new HttpEntity<>(Map.of("email", email, "password", "senha@12345"), jsonHeaders()), String.class);
        assertThat(login.getStatusCode()).as("login: %s", login.getBody()).isEqualTo(HttpStatus.OK);
        JsonNode tokens = json.readTree(login.getBody());
        return new Session(UUID.fromString(tokens.path("merchantId").asText()), tokens.path("accessToken").asText(), email, document);
    }

    private UUID insertApprovedSale(UUID merchantId, String nsu, String authCode) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO core.transaction (id, merchant_id, amount, net_amount, product_type, status, created_at, "
                        + "nsu, auth_code, authorization_code, card_brand, card_bin, card_last_four, card_holder_name, currency) "
                        + "VALUES (?, ?, 150.00, 145.50, 'CREDIT_A_VISTA', 'APPROVED', now(), ?, ?, ?, 'VISA', '435087', '6199', 'FULANO', 'BRL')",
                id, merchantId, nsu, authCode, authCode);
        return id;
    }

    private JsonNode call(Session s, HttpMethod method, String path, Object body, HttpStatus expected) throws Exception {
        HttpHeaders headers = jsonHeaders();
        headers.setBearerAuth(s.token());
        ResponseEntity<String> res = http.exchange(path, method, new HttpEntity<>(body, headers), String.class);
        assertThat(res.getStatusCode()).as("%s %s: %s", method, path, res.getBody()).isEqualTo(expected);
        return res.getBody() == null ? json.createObjectNode() : json.readTree(res.getBody());
    }

    private static boolean acceptedOf(JsonNode configs, String productType) {
        for (JsonNode p : configs.path("acceptance")) {
            if (productType.equals(p.path("productType").asText())) return p.path("accepted").asBoolean();
        }
        throw new AssertionError("produto ausente na resposta: " + productType);
    }

    private static List<String> serials(JsonNode terminals) {
        return java.util.stream.StreamSupport.stream(terminals.spliterator(), false)
                .map(t -> t.path("serialNumber").asText()).toList();
    }

    private static HttpHeaders jsonHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }
}
