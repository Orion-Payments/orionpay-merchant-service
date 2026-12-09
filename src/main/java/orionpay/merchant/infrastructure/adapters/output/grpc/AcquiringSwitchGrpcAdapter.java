package orionpay.merchant.infrastructure.adapters.output.grpc;

import com.orionpay.merchant.grpc.acquirerswitch.v1.AcquiringSwitchServiceGrpc;
import com.orionpay.merchant.grpc.acquirerswitch.v1.AuthorizeRequest;
import com.orionpay.merchant.grpc.acquirerswitch.v1.AuthorizeResponse;
import com.orionpay.merchant.grpc.acquirerswitch.v1.RefundRequest;
import com.orionpay.merchant.grpc.acquirerswitch.v1.RefundResponse;
import io.grpc.StatusRuntimeException;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import orionpay.merchant.application.ports.output.AcquiringSwitchPort;
import orionpay.merchant.domain.model.Authorization;
import orionpay.merchant.domain.model.Refund;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class AcquiringSwitchGrpcAdapter implements AcquiringSwitchPort {

    @GrpcClient("adquiring-switch-service")
    private AcquiringSwitchServiceGrpc.AcquiringSwitchServiceBlockingStub blockingStub;

    /** DB-19: MCC de quem ainda não tem MCC no cadastro (mesmo padrão da compensação no interchange). */
    @Value("${orionpay.authorization.default-mcc:5999}")
    private String defaultMcc = "5999";

    @Override
    public Optional<Authorization.Result> authorizeTransaction(Authorization.Request domainRequest) {
        AuthorizeRequest grpcRequest = toGrpcRequest(domainRequest);
        try {
            // SEC-06: nunca logar a requisição inteira (ela leva o PAN completo e o PIN block).
            log.info("Enviando autorização ao switch: id={} terminal={} valor={} cartão={}",
                    grpcRequest.getId(), grpcRequest.getTerminalId(), grpcRequest.getAmount(), grpcRequest.getPanMasked());

            AuthorizeResponse grpcResponse = blockingStub
                    .withDeadlineAfter(20, TimeUnit.SECONDS)
                    .authorizeTransaction(grpcRequest);

            return Optional.of(toDomainResult(grpcResponse));
        } catch (StatusRuntimeException e) {
            log.error("gRPC error during authorization: {}", e.getStatus(), e);
            return Optional.empty();
        } catch (Exception e) {
            log.error("Error processing gRPC call or message formatting", e);
            return Optional.empty();
        }
    }

    @Override
    public Optional<Refund.Result> refundTransaction(Refund.Request r) {
        RefundRequest grpcRequest = RefundRequest.newBuilder()
                .setId(r.getOriginalTransactionId().toString())
                .setMerchantId(r.getMerchantId().toString())
                .setTerminalId(nullToEmpty(r.getTerminalSerialNumber()))
                .setAmount(r.getAmount().setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString())
                .setCurrencyCode(986)
                .setOriginalNsuAcquirer(nullToEmpty(r.getOriginalNsu()))
                .setOriginalRrn(nullToEmpty(r.getOriginalRrn()))
                .setOriginalAuthorizationCode(nullToEmpty(r.getOriginalAuthorizationCode()))
                .setReason(nullToEmpty(r.getReason()))
                .build();
        try {
            log.info("Enviando estorno ao switch: venda={} terminal={} valor={} nsu={}",
                    grpcRequest.getId(), grpcRequest.getTerminalId(), grpcRequest.getAmount(), grpcRequest.getOriginalNsuAcquirer());
            RefundResponse response = blockingStub
                    .withDeadlineAfter(20, TimeUnit.SECONDS)
                    .refundTransaction(grpcRequest);
            return Optional.of(Refund.Result.builder()
                    .responseCode(response.getStatusCode())
                    .description(response.getDescription())
                    .nsuAcquirer(response.getNsuAcquirer())
                    .refundId(response.getTransactionId())
                    .build());
        } catch (StatusRuntimeException e) {
            // Sem resposta do switch: o estorno não está confirmado. Repetir é seguro (a rede não devolve duas vezes).
            log.error("gRPC error during refund: {}", e.getStatus(), e);
            return Optional.empty();
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private AuthorizeRequest toGrpcRequest(Authorization.Request r) {
        AuthorizeRequest.Builder builder = AuthorizeRequest.newBuilder();

        if (r.getId() != null) {
            builder.setId(r.getId().toString());
        } else {
            builder.setId("");
        }

        if (r.getMerchantId() != null) {
            builder.setMerchantId(r.getMerchantId().toString());
        } else {
            builder.setMerchantId("");
        }

        if (r.getTerminalId() != null) {
            builder.setTerminalId(r.getTerminalId());
        } else {
            builder.setTerminalId("");
        }

        if (r.getPanMasked() != null) {
            builder.setPanMasked(r.getPanMasked());
        } else {
            builder.setPanMasked("");
        }

        if (r.getPan() != null) {
            builder.setPan(r.getPan());
        } else {
            builder.setPan("");
        }

        if (r.getPinBlock() != null) {
            builder.setPinBlockTerminal(r.getPinBlock());
        } else {
            builder.setPinBlockTerminal("");
        }

        // Alterado para usar BigDecimal garantindo a escala de centavos (2 casas decimais)
        builder.setAmount(r.getAmount().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        builder.setCurrencyCode(r.getCurrencyCode());

        // SIM-01: dados da autorização 0100 (modo de entrada, validade, conta, estabelecimento, chip)
        builder.setEntryMode(nullToEmpty(r.getEntryMode()))
                .setCardExpiry(nullToEmpty(r.getCardExpiry()))
                .setProductType(nullToEmpty(r.getProductType()))
                .setInstallments(Math.max(1, r.getInstallments()))
                .setMcc(r.getMcc() == null || r.getMcc().isBlank() ? defaultMcc : r.getMcc())
                .setMerchantDocument(nullToEmpty(r.getMerchantDocument()))
                .setMerchantName(nullToEmpty(r.getMerchantName()))
                .setMerchantCity(nullToEmpty(r.getMerchantCity()))
                .setEmvCryptogram(nullToEmpty(r.getEmvCryptogram()))
                .setEmvAtc(nullToEmpty(r.getEmvAtc()))
                .setEmvIad(nullToEmpty(r.getEmvIad()))
                .setEmvAip(nullToEmpty(r.getEmvAip()));

        return builder.build();
    }

    /**
     * DB-05: NSU e código de autorização vêm dos campos próprios do contrato. Campo ausente vira nulo;
     * o código de resposta nunca ocupa o lugar deles. Quem decide recusar é o caso de uso.
     */
    private Authorization.Result toDomainResult(AuthorizeResponse r) {
        return Authorization.Result.builder()
                .id(UUID.fromString(r.getTransactionId()))
                .responseCode(r.getStatusCode())
                .nsuAcquirer(blankToNull(r.getNsuAcquirer()))
                .nsuBrand(blankToNull(r.getNsuBrand()))
                .authorizationCode(blankToNull(r.getAuthorizationCode()))
                .authorizedAt(Instant.now())
                .build();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}