package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.excepion.ConflictException;
import orionpay.merchant.domain.excepion.TerminalNotFoundException;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.domain.model.enums.TerminalStatus;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TerminalRepository;

import java.util.UUID;

/**
 * Cadastro e bloqueio de terminal pelo próprio lojista (portal). O lojista vem sempre do token.
 * <ul>
 *   <li>Cadastro: o terminal nasce ATIVO e vinculado ao lojista (modelo do SoftPOS: o lojista registra o celular).
 *       Serial já em uso, de qualquer lojista, é recusado com 409.</li>
 *   <li>Bloqueio: alterna entre ATIVO e INATIVO. Terminal cancelado, em estoque ou em trânsito não muda pelo portal
 *       (409). Terminal de outro lojista responde 404, como se não existisse.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ManageMerchantTerminalsUseCase {

    private final TerminalRepository terminalRepository;

    @Transactional
    public Terminal register(UUID merchantId, String serialNumber, String model) {
        String serial = serialNumber.trim().toUpperCase();
        if (terminalRepository.findBySerialNumber(serial).isPresent()) {
            throw new ConflictException("Já existe um terminal com o serial " + serial + ".", "TERMINAL_SERIAL_IN_USE");
        }
        Terminal terminal = new Terminal(UUID.randomUUID(), serial, blankToNull(model), merchantId);
        terminal.activate();
        try {
            Terminal saved = terminalRepository.save(terminal);
            log.info("Terminal {} cadastrado pelo lojista {}", serial, merchantId);
            return saved;
        } catch (DataIntegrityViolationException e) {
            // Dois cadastros simultâneos do mesmo serial: o índice único do banco decide
            throw new ConflictException("Já existe um terminal com o serial " + serial + ".", "TERMINAL_SERIAL_IN_USE");
        }
    }

    @Transactional
    public Terminal toggleStatus(UUID merchantId, UUID terminalId) {
        Terminal terminal = terminalRepository.findById(terminalId)
                .filter(t -> merchantId.equals(t.getMerchantId()))
                .orElseThrow(() -> new TerminalNotFoundException(terminalId));

        if (terminal.getStatus() == TerminalStatus.ACTIVE) {
            terminal.deactivate();
        } else if (terminal.getStatus() == TerminalStatus.INACTIVE) {
            terminal.activate();
        } else {
            throw new ConflictException("Terminal " + terminal.getStatus().getDescription().toLowerCase()
                    + " não pode ser bloqueado nem liberado pelo portal.", "TERMINAL_STATUS_LOCKED");
        }
        Terminal saved = terminalRepository.save(terminal);
        log.info("Terminal {} do lojista {} agora está {}", terminal.getSerialNumber(), merchantId, saved.getStatus());
        return saved;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
