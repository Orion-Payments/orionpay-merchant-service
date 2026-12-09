package orionpay.merchant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import orionpay.merchant.config.JpaConfig;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DB-03: banco vazio + Flyway reproduz o schema, e a aplicação sobe com ddl-auto=validate (o Hibernate confere
 * todas as entidades contra o schema das migrations; qualquer divergência derruba o contexto e este teste).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(JpaConfig.class)
@TestPropertySource(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class FlywayMigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void emptyDatabase_migratesAllVersions_andEntitiesValidate() {
        List<String> applied = jdbc.queryForList(
                "SELECT version FROM core.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank", String.class);

        assertThat(applied).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'core' AND table_name = 'merchant' AND column_name = 'mcc'",
                Integer.class)).as("V11 (DB-19): core.merchant.mcc").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM pg_indexes WHERE schemaname = 'accounting' AND indexname = 'ux_ledger_entry_reference_key'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema IN ('core','ops','accounting','audit') AND table_type = 'BASE TABLE'",
                Integer.class)).as("as 20 tabelas do serviço (V10: ops.merchant_acceptance) + o histórico do Flyway").isEqualTo(21);
    }
}
