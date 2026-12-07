package orionpay.merchant.domain.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.infrastructure.adapters.output.persistence.reposittory.TerminalRepository;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Terminais do lojista para o portal. O {@code merchantId} vem sempre do token (o controller nunca recebe o lojista
 * do cliente), então um lojista só vê os próprios terminais.
 */
@Service
@RequiredArgsConstructor
public class ListMerchantTerminalsUseCase {

    private final TerminalRepository terminalRepository;

    @Transactional(readOnly = true)
    public List<Terminal> execute(UUID merchantId) {
        return terminalRepository.findAllByMerchantId(merchantId).stream()
                .sorted(Comparator.comparing(Terminal::getSerialNumber))
                .toList();
    }
}
