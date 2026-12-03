package orionpay.merchant.infrastructure.adapters.output.persistence.reposittory;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.config.JpaConfig;
import orionpay.merchant.domain.model.enums.SettlementStatus;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.SettlementEntryEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.projection.AgendaItemProjection;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-04: o detalhe da liquidação é filtrado pelo lojista no próprio SQL.
 * Roda contra Postgres real porque a query é nativa.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(JpaConfig.class)
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.create_namespaces=true"
})
class JpaSettlementEntryRepositoryTest {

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

    @Autowired
    private JpaSettlementEntryRepository repository;

    @Test
    void shouldReturnDetail_WhenSettlementBelongsToMerchant() {
        // Given
        UUID merchantA = UUID.randomUUID();
        SettlementEntryEntity settlement = repository.saveAndFlush(settlementOf(merchantA));

        // When
        Optional<AgendaItemProjection> detail = repository.findDetailByIdAndMerchantId(settlement.getId(), merchantA);

        // Then
        assertThat(detail).isPresent();
        assertThat(detail.get().getIdExt()).isEqualTo(settlement.getId());
    }

    @Test
    void shouldReturnEmpty_WhenSettlementBelongsToAnotherMerchant() {
        // Given: liquidação de B
        UUID merchantA = UUID.randomUUID();
        UUID merchantB = UUID.randomUUID();
        SettlementEntryEntity settlementOfB = repository.saveAndFlush(settlementOf(merchantB));

        // When: lojista A busca pelo id da liquidação de B
        Optional<AgendaItemProjection> detail = repository.findDetailByIdAndMerchantId(settlementOfB.getId(), merchantA);

        // Then
        assertThat(detail).isEmpty();
    }

    private SettlementEntryEntity settlementOf(UUID merchantId) {
        LocalDateTime now = LocalDateTime.now();
        SettlementEntryEntity entry = new SettlementEntryEntity(); // id gerado pelo Hibernate
        entry.setTransactionId(UUID.randomUUID());
        entry.setMerchantId(merchantId);
        entry.setInstallmentNumber(1);
        entry.setTotalInstallments(1);
        entry.setAmount(new BigDecimal("100.00"));
        entry.setOriginalAmount(new BigDecimal("100.00"));
        entry.setMdrPercentage(new BigDecimal("0.0350"));
        entry.setMdrAmount(new BigDecimal("3.50"));
        entry.setNetAmount(new BigDecimal("96.50"));
        entry.setExpectedSettlementDate(now.plusDays(30));
        entry.setStatus(SettlementStatus.SCHEDULED);
        entry.setCreatedAt(now);
        entry.setUpdatedAt(now);
        entry.setProcessedAt(now);
        return entry;
    }
}
