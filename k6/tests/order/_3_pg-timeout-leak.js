import {runPurchaseScenario} from '../../scenarios/order/purchase-scenario.js';
import {initTimeoutScenario} from "../../scenarios/order/wiremock-setup.js";


export function setup() {
    initTimeoutScenario();
}


export const options = {
    scenarios: {
        pg_delay_test: {
            executor: 'constant-vus', // 100명을 고정으로 유지하여 자원 고갈 유도
            vus: 100,                 // 제안하신 타깃 VU 100명 설정
            duration: '3m',           // 3분 동안 지속하며 커넥션 누수나 행업 현상 관찰
        },
    },
    // 이 시나리오의 핵심은 PG와의 연결이 끊겼을 때(CONNECTION_RESET_BY_PEER)
    // resilience4j 재시도(tossConfirmRetry: 최대 3회, 1초 간격)가 실제로 도는지,
    // 그리고 커넥션 풀/스레드가 새어나가지 않고 정상적으로 회수되는지 확인하는 것입니다.
    // (예전처럼 응답만 지연시키는 방식으로는 CONNECT_TIMEOUT_MILLIS/ReadTimeout 중 어느 것도
    // 걸리지 않아 타임아웃 자체가 재현되지 않았다.)
    thresholds: {
        // 재시도 3회(1초 간격) + 네트워크 마진을 고려한 상한선
        http_req_duration: ['p(99)<5000'],
    },
};

export default function () {
    runPurchaseScenario();
};