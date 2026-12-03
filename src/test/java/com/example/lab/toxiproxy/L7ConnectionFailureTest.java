package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import com.example.lab.ExchangeRateUnavailableException;

import eu.rekawek.toxiproxy.model.ToxicDirection;

public class L7ConnectionFailureTest extends ToxiproxyTestSupport {

	@Test
	void reset_peer는_연결을_RST로_끊는다() throws IOException {
		proxy.toxics().resetPeer("rst", ToxicDirection.DOWNSTREAM, 0);

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class);
	}

	@Test
	void 프록시를_끄면_외부_API가_내려간_것과_같다() throws IOException {
		proxy.disable(); // 기존 연결을 닫고 더 이상 연결을 받지 않음

		assertThatThrownBy(() -> service.getRate("USD"))
			.isInstanceOf(ExchangeRateUnavailableException.class)
			.hasCauseInstanceOf(ResourceAccessException.class);

		// 요청은 WireMock까지 가지 못한다.
		upstream.verify(0, getRequestedFor(urlEqualTo("/rates/USD")));
	}

	@Test
	void 프록시를_다시_켜면_복구된다() throws IOException {
		proxy.disable();
		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class);

		proxy.enable();

		assertThat(service.getRate("USD").rate()).isEqualTo(1380.5);
	}
}
