package orionpay.merchant.domain.model;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * FIN-09: identificador fim a fim do PIX (padrão Bacen, 32 caracteres):
 * "E" + ISPB do participante (8 dígitos) + data/hora UTC yyyyMMddHHmm (12) + 11 caracteres alfanuméricos.
 *
 * O saque grava esse id em accounting.payout.external_reference antes de chamar o banco; é por ele que o
 * orionpay-merchant-payout consulta o banco quando o saque fica preso por timeout (ADR 0002).
 */
@Component
public class PixEndToEndIdGenerator {

    private static final String ALPHANUMERIC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final DateTimeFormatter UTC_MINUTE = DateTimeFormatter.ofPattern("yyyyMMddHHmm").withZone(ZoneOffset.UTC);

    private final String ispb;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public PixEndToEndIdGenerator(@Value("${orionpay.pix.ispb:00000000}") String ispb) {
        this(ispb, Clock.systemUTC());
    }

    public PixEndToEndIdGenerator(String ispb, Clock clock) {
        if (ispb == null || !ispb.matches("\\d{8}")) {
            throw new IllegalArgumentException("ISPB deve ter 8 dígitos (orionpay.pix.ispb).");
        }
        this.ispb = ispb;
        this.clock = clock;
    }

    public String generate() {
        StringBuilder id = new StringBuilder(32).append('E').append(ispb).append(UTC_MINUTE.format(clock.instant()));
        for (int i = 0; i < 11; i++) {
            id.append(ALPHANUMERIC.charAt(random.nextInt(ALPHANUMERIC.length())));
        }
        return id.toString();
    }
}
