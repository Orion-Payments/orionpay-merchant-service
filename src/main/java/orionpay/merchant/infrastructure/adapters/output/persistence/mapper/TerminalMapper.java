package orionpay.merchant.infrastructure.adapters.output.persistence.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import orionpay.merchant.domain.model.Terminal;
import orionpay.merchant.domain.model.Transaction;
import orionpay.merchant.infrastructure.adapters.output.persistence.entity.MerchantEntity;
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

    /**
     * Leva o dono como referência (só o id): core.terminal.merchant_id é obrigatório.
     */
    default TerminalEntity toEntity(Terminal domain) {
        if (domain == null) {
            return null;
        }
        TerminalEntity entity = new TerminalEntity();
        entity.setId(domain.getId());
        entity.setSerialNumber(domain.getSerialNumber());
        entity.setModel(domain.getModel());
        entity.setStatus(domain.getStatus());
        if (domain.getMerchantId() != null) {
            MerchantEntity merchant = new MerchantEntity();
            merchant.setId(domain.getMerchantId());
            entity.setMerchant(merchant);
        }
        return entity;
    }

    @Mapping(source = "netAmount", target = "netAmount") // Certifique-se que o nome é idêntico nos dois lados
    TransactionEntity toEntity(Transaction domain);
}