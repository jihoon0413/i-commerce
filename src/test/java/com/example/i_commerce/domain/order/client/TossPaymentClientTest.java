package com.example.i_commerce.domain.order.client;

import static org.assertj.core.api.Assertions.assertThat;

import io.netty.handler.timeout.ReadTimeoutException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClientRequestException;

class TossPaymentClientTest {

    private final TossPaymentClient client = new TossPaymentClient(null);

    @Test
    @DisplayName("응답 타임아웃(ReadTimeoutException)은 PG 도달 여부가 불확실하므로 재시도 대상에서 제외한다.")
    void readTimeout_isResponseUncertain() {
        WebClientRequestException e = requestException(ReadTimeoutException.INSTANCE);

        assertThat(client.isResponseUncertain(e)).isTrue();
    }

    @Test
    @DisplayName("응답 타임아웃(TimeoutException)도 PG 도달 여부가 불확실하므로 재시도 대상에서 제외한다.")
    void responseTimeout_isResponseUncertain() {
        WebClientRequestException e = requestException(new TimeoutException("response timeout"));

        assertThat(client.isResponseUncertain(e)).isTrue();
    }

    @Test
    @DisplayName("연결 자체 실패(ConnectException)는 PG에 도달하지 않았으므로 재시도 대상으로 분류한다.")
    void connectException_isNotResponseUncertain() {
        WebClientRequestException e = requestException(new ConnectException("Connection refused"));

        assertThat(client.isResponseUncertain(e)).isFalse();
    }

    @Test
    @DisplayName("DNS 조회 실패(UnknownHostException)도 PG에 도달하지 않았으므로 재시도 대상으로 분류한다.")
    void unknownHostException_isNotResponseUncertain() {
        WebClientRequestException e = requestException(new UnknownHostException("api.tosspayments.com"));

        assertThat(client.isResponseUncertain(e)).isFalse();
    }

    private WebClientRequestException requestException(Throwable cause) {
        return new WebClientRequestException(
            cause, HttpMethod.POST, URI.create("https://api.tosspayments.com/v1/payments/confirm"),
            HttpHeaders.EMPTY);
    }
}
