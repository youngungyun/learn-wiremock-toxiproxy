package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import eu.rekawek.toxiproxy.Proxy;

public class L5ToxiproxySetupTest extends ToxiproxyTestSupport {

	@Value("${exchange.base-url}")
	String baseUrl;

	@Test
	void 앱은_Toxiproxy_주소를_바라본다() throws IOException {
		assertThat(baseUrl).endsWith(":" + toxiproxy.getMappedPort(PROXY_PORT));
		assertThat(toxiproxyClient.getProxies())
			.extracting(Proxy::getName)
			.containsExactly("exchange-api");

	}

	@Test
	void toxic이_없으면_프록시를_투명하다() {
		assertThat(client.getRate("USD").rate()).isEqualTo(1380.5);

		// 요청이 Toxiproxy를 지나 WireMock까지 도착했다.
		upstream.verify(1, getRequestedFor(urlEqualTo("/rates/USD")));
	}
}
