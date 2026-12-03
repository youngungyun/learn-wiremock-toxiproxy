package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import com.github.tomakehurst.wiremock.stubbing.Scenario;

import eu.rekawek.toxiproxy.model.ToxicDirection;

public class L8CombinedTest extends ToxiproxyTestSupport {

	@Test
	void HTTP_레벨_타임아웃_WireMock_요청은_서버에_도착했다() {
		upstream.stubFor(get("/rates/USD").willReturn(okJson(USD)
			.withFixedDelay(1_500)));

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class)
			.hasRootCauseInstanceOf(SocketTimeoutException.class);

		upstream.verify(1, getRequestedFor(urlEqualTo("/rates/USD")));
	}

	@Test
	void 네트워크_레벨_타임아웃_Toxiproxy_요청은_서버에_도착하지_못한다() throws IOException {
		proxy.toxics().timeout("drop-request", ToxicDirection.UPSTREAM, 0);

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class)
			.hasRootCauseInstanceOf(SocketTimeoutException.class);

		upstream.verify(0, getRequestedFor(urlEqualTo("/rates/USD")));
	}

	@Test
	void 느린_네트워크와_일시적_503이_겹쳐도_재시도로_복구된다() throws IOException {
		// HTTP 레벨 (WireMock): 첫 요청 503, 다음 요청 200
		upstream.resetAll();
		upstream.stubFor(get("/rates/USD").inScenario("flaky")
			.whenScenarioStateIs(Scenario.STARTED)
			.willReturn(serviceUnavailable())
			.willSetStateTo("ok"));
		upstream.stubFor(get("/rates/USD").inScenario("flaky")
			.whenScenarioStateIs("ok")
			.willReturn(okJson(USD)));

		// 네트워크 레벨 (Toxiproxy): 모든 응답 300ms 지연
		proxy.toxics().latency("slow-network", ToxicDirection.DOWNSTREAM, 300);

		long start = System.nanoTime();
		assertThat(service.getRate("USD").rate()).isEqualTo(1380.5);
		Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

		assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofMillis(600));
		upstream.verify(2, getRequestedFor(urlEqualTo("/rates/USD")));
	}
}
