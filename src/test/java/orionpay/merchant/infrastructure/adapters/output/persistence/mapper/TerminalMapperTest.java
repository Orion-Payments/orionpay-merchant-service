package orionpay.merchant.infrastructure.adapters.output.persistence.mapper;

import org.junit.jupiter.api.Test;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.domain.model.enums.TerminalStatus;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.MerchantEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.TerminalEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * O terminal lido do banco precisa trazer o dono e o status reais: a autorização (SEC-02)
 * decide por eles. Antes, o mapeamento devolvia merchantId nulo e status INACTIVE para todo terminal.
 */
class TerminalMapperTest {

    private final TerminalMapper mapper = new TerminalMapperImpl();

    @Test
    void shouldMapOwnerAndStatus_WhenReadingTerminalFromDatabase() {
        // Given
        UUID merchantId = UUID.randomUUID();
        MerchantEntity merchant = new MerchantEntity();
        merchant.setId(merchantId);
        TerminalEntity entity = new TerminalEntity();
        entity.setId(UUID.randomUUID());
        entity.setSerialNumber("POS-ORION-992");
        entity.setModel("SoftPOS");
        entity.setStatus(TerminalStatus.ACTIVE);
        entity.setMerchant(merchant);

        // When
        Terminal terminal = mapper.toDomain(entity);

        // Then
        assertThat(terminal.getMerchantId()).isEqualTo(merchantId);
        assertThat(terminal.getStatus()).isEqualTo(TerminalStatus.ACTIVE);
        assertThat(terminal.getSerialNumber()).isEqualTo("POS-ORION-992");
    }

    @Test
    void shouldKeepNonActiveStatus_WhenReadingTerminalFromDatabase() {
        // Given: status que não é ACTIVE nem INACTIVE
        TerminalEntity entity = new TerminalEntity();
        entity.setId(UUID.randomUUID());
        entity.setSerialNumber("SN-1");
        entity.setStatus(TerminalStatus.IN_TRANSIT);
        MerchantEntity merchant = new MerchantEntity();
        merchant.setId(UUID.randomUUID());
        entity.setMerchant(merchant);

        // When / Then
        assertThat(mapper.toDomain(entity).getStatus()).isEqualTo(TerminalStatus.IN_TRANSIT);
    }

    @Test
    void shouldKeepOwner_WhenConvertingTerminalToEntity() {
        // Given: merchant_id é obrigatório na tabela core.terminal
        UUID merchantId = UUID.randomUUID();
        Terminal terminal = Terminal.restore(UUID.randomUUID(), "SN-2", "POS", merchantId, TerminalStatus.ACTIVE);

        // When
        TerminalEntity entity = mapper.toEntity(terminal);

        // Then
        assertThat(entity.getMerchant()).isNotNull();
        assertThat(entity.getMerchant().getId()).isEqualTo(merchantId);
        assertThat(entity.getStatus()).isEqualTo(TerminalStatus.ACTIVE);
    }
}
