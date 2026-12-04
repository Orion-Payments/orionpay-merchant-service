package orionpay.merchant.infrastructure.adapters.output.grpc;

import com.orionpay.merchant.grpc.acquirerswitch.v1.AcquiringSwitchServiceGrpc;
import com.orionpay.merchant.grpc.acquirerswitch.v1.AuthorizeRequest;
import com.orionpay.merchant.grpc.acquirerswitch.v1.AuthorizeResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import orionpay.merchant.domain.model.Authorization;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DB-05: o NSU gravado é o que o switch devolve; o código de resposta nunca ocupa o lugar do NSU.
 */
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class AcquiringSwitchGrpcAdapterTest {

    private AcquiringSwitchServiceGrpc.AcquiringSwitchServiceBlockingStub stub;
    private AcquiringSwitchGrpcAdapter adapter;

    @BeforeEach
    void setUp() {
        stub = mock(AcquiringSwitchServiceGrpc.AcquiringSwitchServiceBlockingStub.class);
        when(stub.withDeadlineAfter(anyLong(), any(TimeUnit.class))).thenReturn(stub);
        adapter = new AcquiringSwitchGrpcAdapter();
        ReflectionTestUtils.setField(adapter, "blockingStub", stub);
    }

    @Test
    void shouldNotUseResponseCodeAsNsu_WhenSwitchDoesNotReturnNsu() {
        // Given: switch aprova ("00") sem devolver NSU (contrato antigo)
        when(stub.authorizeTransaction(any(AuthorizeRequest.class))).thenReturn(AuthorizeResponse.newBuilder()
                .setTransactionId(UUID.randomUUID().toString())
                .setStatusCode("00")
                .build());

        // When
        Optional<Authorization.Result> result = adapter.authorizeTransaction(request());

        // Then
        assertThat(result).isPresent();
        assertThat(result.get().getResponseCode()).isEqualTo("00");
        assertThat(result.get().getNsuAcquirer()).isNull();
        assertThat(result.get().getNsuBrand()).isNull();
    }

    /** SEC-06: o log do envio ao switch não pode conter o PAN (antes logava o JSON inteiro da requisição). */
    @Test
    void shouldNotLogFullPan_WhenSendingToSwitch(org.springframework.boot.test.system.CapturedOutput output) {
        when(stub.authorizeTransaction(any(AuthorizeRequest.class))).thenReturn(AuthorizeResponse.newBuilder()
                .setTransactionId(UUID.randomUUID().toString()).setStatusCode("00").build());

        adapter.authorizeTransaction(request());

        assertThat(output.getAll()).doesNotContain("4111111111111111");
    }

    @Test
    void shouldMapNsuAndAuthorizationCode_WhenSwitchReturnsThem() {
        // Given: contrato novo
        when(stub.authorizeTransaction(any(AuthorizeRequest.class))).thenReturn(AuthorizeResponse.newBuilder()
                .setTransactionId(UUID.randomUUID().toString())
                .setStatusCode("00")
                .setNsuAcquirer("000123")
                .setNsuBrand("612345678901")
                .setAuthorizationCode("A1B2C3")
                .build());

        // When
        Authorization.Result result = adapter.authorizeTransaction(request()).orElseThrow();

        // Then
        assertThat(result.getNsuAcquirer()).isEqualTo("000123");
        assertThat(result.getNsuBrand()).isEqualTo("612345678901");
        assertThat(result.getAuthorizationCode()).isEqualTo("A1B2C3");
    }

    private Authorization.Request request() {
        return Authorization.Request.builder()
                .id(UUID.randomUUID())
                .merchantId(UUID.randomUUID())
                .terminalId("SN-A")
                .amount(new BigDecimal("10.00"))
                .pinBlock("")
                .panMasked("411111******1111")
                .pan("4111111111111111")
                .build();
    }
}
