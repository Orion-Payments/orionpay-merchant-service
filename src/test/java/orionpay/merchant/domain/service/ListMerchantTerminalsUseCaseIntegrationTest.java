package orionpay.merchant.domain.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.domain.model.enums.TerminalStatus;
import orionpay.merchant.infrastructure.adapters.output.persistence.TerminalRepositoryAdapter;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Terminais do portal do lojista: o lojista vê só os próprios terminais, com o status gravado. Banco real porque o
 * isolamento depende da consulta por lojista.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import({JpaConfig.class, ListMerchantTerminalsUseCase.class, TerminalRepositoryAdapter.class,
        ListMerchantTerminalsUseCaseIntegrationTest.Mappers.class})
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.create_namespaces=true"
})
class ListMerchantTerminalsUseCaseIntegrationTest {

    @Configuration
    @ComponentScan("orionpay.merchant.infrastructure.adapters.output.persistence.mapper")
    static class Mappers {}

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("orionpay_test")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private ListMerchantTerminalsUseCase useCase;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void shouldListOnlyTheMerchantOwnTerminals_WithPersistedStatus() {
        UUID lojistaA = merchant();
        UUID lojistaB = merchant();
        terminal(lojistaA, "POS-A-01", "SoftPOS", "ACTIVE");
        terminal(lojistaA, "POS-A-02", "Pax A920", "INACTIVE");
        terminal(lojistaB, "POS-B-01", "SoftPOS", "ACTIVE");

        List<Terminal> deA = useCase.execute(lojistaA);

        assertThat(deA).extracting(Terminal::getSerialNumber).containsExactly("POS-A-01", "POS-A-02");
        assertThat(deA).extracting(Terminal::getStatus).containsExactly(TerminalStatus.ACTIVE, TerminalStatus.INACTIVE);
        assertThat(deA).allSatisfy(t -> assertThat(t.getMerchantId()).isEqualTo(lojistaA));
    }

    @Test
    void shouldReturnEmptyList_WhenMerchantHasNoTerminals() {
        assertThat(useCase.execute(merchant())).isEmpty();
    }

    private UUID merchant() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO core.merchant (id, document, legal_name, email, status, created_at) VALUES (?, ?, 'Lojista', ?, 'ACTIVE', now())",
                id, String.format("%014d", ThreadLocalRandom.current().nextLong(100_000_000_000_000L)), id + "@t.com");
        return id;
    }

    private void terminal(UUID merchantId, String serial, String model, String status) {
        jdbc.update("INSERT INTO core.terminal (id, created_at, model, serial_number, status, merchant_id) VALUES (?, now(), ?, ?, ?, ?)",
                UUID.randomUUID(), model, serial, status, merchantId);
    }
}
