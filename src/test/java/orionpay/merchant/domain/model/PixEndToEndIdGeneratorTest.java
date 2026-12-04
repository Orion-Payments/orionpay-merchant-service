package orionpay.merchant.domain.model;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FIN-09: identificador fim a fim do PIX (padrão Bacen): "E" + ISPB (8) + data/hora UTC yyyyMMddHHmm (12)
 * + 11 caracteres alfanuméricos = 32. É o que permite consultar o banco sobre um saque preso.
 */
class PixEndToEndIdGeneratorTest {

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-04T21:07:00Z"), ZoneId.of("America/Sao_Paulo"));

    @Test
    void shouldFollowBacenFormat_WithIspbAndUtcTimestamp() {
        String id = new PixEndToEndIdGenerator("12345678", clock).generate();

        assertThat(id).hasSize(32).matches("^E12345678202612042107[A-Za-z0-9]{11}$");
    }

    @Test
    void shouldBeUniquePerCall() {
        PixEndToEndIdGenerator generator = new PixEndToEndIdGenerator("12345678", clock);

        assertThat(generator.generate()).isNotEqualTo(generator.generate());
    }
}
