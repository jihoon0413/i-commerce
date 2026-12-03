package com.example.i_commerce.domain.order.integration;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;

import com.example.i_commerce.domain.order.client.TossPaymentClient;
import com.example.i_commerce.domain.order.config.WebClientConfig;
import com.example.i_commerce.domain.order.exception.PaymentErrorCode;
import com.example.i_commerce.domain.order.repository.DeliveryRepository;
import com.example.i_commerce.domain.order.repository.OrderRepository;
import com.example.i_commerce.domain.order.repository.PaymentRepository;
import com.example.i_commerce.domain.order.service.PaymentService;
import com.example.i_commerce.domain.order.service.dto.PaymentConfirmRequest;
import com.example.i_commerce.global.exception.AppException;
import io.github.resilience4j.springboot3.retry.autoconfigure.RetryAutoConfiguration;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * k6 wiremock-setup.js의 initTimeoutScenario()가 fixedDelayMilliseconds(응답 지연) 대신
 * fault: CONNECTION_RESET_BY_PEER(연결 끊김)로 바뀐 것과 같은 상황을, 실제 운영 설정
 * (WebClientConfig + TossPaymentClient + resilience4j tossConfirmRetry)으로 재현한다.
 * PG가 연결을 수락한 뒤 바로 끊어버리면(응답 지연이 아니라 연결 자체 실패) 재시도가
 * 실제로 최대 횟수(3회)만큼 도는지, 그리고 폴백에서 PG 상태조회로 넘어가는지 검증한다.
 */
@ExtendWith(SpringExtension.class)
@Import(RetryAutoConfiguration.class)
@EnableAspectJAutoProxy(proxyTargetClass = true)
@TestPropertySource(properties = {
        "toss.secretKey=test_secret_key",
        "resilience4j.retry.instances.tossConfirmRetry.maxAttempts=3",
        "resilience4j.retry.instances.tossConfirmRetry.waitDuration=100ms",
        "resilience4j.retry.instances.tossConfirmRetry.ignoreExceptions[0]=org.springframework.web.reactive.function.client.WebClientResponseException$BadRequest",
        "resilience4j.retry.instances.tossConfirmRetry.ignoreExceptions[1]=org.springframework.web.reactive.function.client.WebClientResponseException$Unauthorized",
        "resilience4j.retry.instances.tossConfirmRetry.ignoreExceptions[2]=org.springframework.web.reactive.function.client.WebClientResponseException$Forbidden",
        "resilience4j.retry.instances.tossConfirmRetry.ignoreExceptions[3]=org.springframework.web.reactive.function.client.WebClientResponseException$NotFound",
        "resilience4j.retry.instances.tossConfirmRetry.ignoreExceptions[4]=com.example.i_commerce.domain.order.exception.PaymentGatewayTimeoutException"
})
@SpringJUnitConfig(classes = { PaymentService.class, TossPaymentClient.class, WebClientConfig.class })
class PaymentConfirmConnectionResetRetryTest {

    private static ServerSocket serverSocket;
    private static final AtomicInteger confirmAttempts = new AtomicInteger();
    private static final AtomicInteger statusCheckAttempts = new AtomicInteger();

    @MockitoSpyBean
    private PaymentService paymentService;

    @MockitoBean private PaymentRepository paymentRepository;
    @MockitoBean private OrderRepository orderRepository;
    @MockitoBean private DeliveryRepository deliveryRepository;
    @MockitoBean private ApplicationEventPublisher publisher;

    @DynamicPropertySource
    static void registerPgBaseUrl(DynamicPropertyRegistry registry) throws IOException {
        serverSocket = new ServerSocket(0);
        acceptAndResetConnections(serverSocket);
        registry.add("toss.baseUrl", () -> "http://localhost:" + serverSocket.getLocalPort());
    }

    @AfterEach
    void closeServer() throws IOException {
        serverSocket.close();
    }

    // PG가 연결을 수락한 뒤 응답 없이 바로 리셋해버리는 상황(WireMock의
    // fault: CONNECTION_RESET_BY_PEER와 동등)을 재현한다.
    private static void acceptAndResetConnections(ServerSocket serverSocket) {
        Thread acceptLoop = new Thread(() -> {
            while (!serverSocket.isClosed()) {
                try {
                    Socket socket = serverSocket.accept();
                    try {
                        socket.setSoTimeout(2000);
                        BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream()));
                        String requestLine = reader.readLine();
                        if (requestLine != null && requestLine.startsWith("POST")) {
                            confirmAttempts.incrementAndGet();
                        } else if (requestLine != null && requestLine.startsWith("GET")) {
                            statusCheckAttempts.incrementAndGet();
                        }
                    } catch (IOException ignored) {
                        // 읽기 실패해도 연결 시도 자체는 발생한 것이므로 무시하고 리셋 진행
                    } finally {
                        socket.setSoLinger(true, 0); // 즉시 RST로 연결 리셋
                        socket.close();
                    }
                } catch (IOException e) {
                    break;
                }
            }
        });
        acceptLoop.setDaemon(true);
        acceptLoop.start();
    }

    @Test
    @DisplayName("[결제 재시도] PG 연결이 리셋되면(CONNECTION_RESET) 승인 요청이 최대 횟수만큼 재시도되고, 이후 폴백에서 PG 상태를 조회한다.")
    void requestConfirm_ConnectionReset_RetriesThenFallsBackToStatusCheck() {
        PaymentConfirmRequest dto = new PaymentConfirmRequest("PAYMENT_1", "toss_1_123", 10000);

        assertThatThrownBy(() -> paymentService.requestConfirm(dto))
            .isInstanceOf(AppException.class)
            .hasMessage(PaymentErrorCode.PAYMENT_NETWORK_TIMEOUT.getMessage());

        // 같은 승인 요청(POST /confirm)이 재시도 최대 횟수(3회)만큼 그대로 나갔는지 확인한다.
        // (응답 타임아웃이었다면 재시도 없이 1번만 나가고 바로 폴백으로 갔어야 한다.)
        assertThat(confirmAttempts.get()).isEqualTo(3);
        // 재시도 소진 후 폴백에서 PG 상태조회(GET)를 1번 호출했는지 확인한다.
        assertThat(statusCheckAttempts.get()).isEqualTo(1);
    }
}
