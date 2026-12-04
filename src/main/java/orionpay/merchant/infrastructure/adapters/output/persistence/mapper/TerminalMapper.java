package orionpay.merchant.infrastructure.adapters.output.persistence.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.domain.model.Transaction;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.TerminalEntity;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.TransactionEntity;

@Mapper(componentModel = "spring")
public interface TerminalMapper {
    /**
     * Mapeamento manual: o MapStruct não preenchia o dono (merchant.id) nem o status
     * (o construtor do domínio força INACTIVE), e a autorização decide por esses dois (SEC-02).
     */
    default Terminal toDomain(TerminalEntity entity) {
        if (entity == null) {
            return null;
        }
        return Terminal.restore(
                entity.getId(),
                entity.getSerialNumber(),
                entity.getModel(),
                entity.getMerchant() != null ? entity.getMerchant().getId() : null,
                entity.getStatus());
    }

    @Mapping(target = "merchant", ignore = true)
    TerminalEntity toEntity(Terminal domain);

    @Mapping(source = "netAmount", target = "netAmount") // Certifique-se que o nome é idêntico nos dois lados
    TransactionEntity toEntity(Transaction domain);
}