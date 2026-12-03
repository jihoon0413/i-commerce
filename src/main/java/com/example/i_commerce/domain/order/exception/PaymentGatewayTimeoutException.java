package com.example.i_commerce.domain.order.exception;

// PG로 보낸 요청이 도달했는지 알 수 없는 응답 타임아웃을 나타낸다.
// 같은 승인 요청을 그대로 재전송하면 중복 승인 위험이 있으므로 재시도 대상에서 제외하고,
// PG 상태조회 폴백으로 바로 넘겨서 실제 처리 결과를 먼저 확인하도록 한다.
public class PaymentGatewayTimeoutException extends RuntimeException {

    public PaymentGatewayTimeoutException(Throwable cause) {
        super(cause);
    }
}
