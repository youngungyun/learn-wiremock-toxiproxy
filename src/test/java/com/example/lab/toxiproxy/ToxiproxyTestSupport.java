package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.*;

import java.io.IOException;
import java.io.UncheckedIOException;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.Testcontainers;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

import com.example.lab.ExchangeRateClient;
import com.example.lab.ExchangeRateService;
import com.github.tomakehurst.wiremock.WireMockServer;

import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;

@SpringBootTest
public class ToxiproxyTestSupport {

	static final String TOXIPROXY_IMAGE = "ghcr.io/shopify/toxiproxy:2.13.0";
	static final int PROXY_PORT = 8666; // 컨테이너 안에서 프록시가 듣는 포트

	static final String USD = """
		{"currency": "USD", "rate": 1380.5}
		""";

	static final WireMockServer upstream = new WireMockServer(options().dynamicPort());
	static final ToxiproxyContainer toxiproxy = new ToxiproxyContainer(TOXIPROXY_IMAGE);
	static final ToxiproxyClient toxiproxyClient;
	static final Proxy proxy;

	static {
		upstream.start(); // 1) 가짜 외부 API
		Testcontainers.exposeHostPorts(upstream.port()); // 2) 컨테이너 -> 호스트 접근 허용
		toxiproxy.start(); // 3) Toxiproxy 시작

		toxiproxyClient = new ToxiproxyClient(toxiproxy.getHost(), toxiproxy.getControlPort());
		try {
			proxy = toxiproxyClient.createProxy(
				"exchange-api",
				"0.0.0.0:" + PROXY_PORT,
				"host.testcontainers.internal:" + upstream.port()
			);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	// 앱이 WireMock이 아니라 Toxiproxy 주소를 호출하게 한다.
	@DynamicPropertySource
	static void exchangeApiThroughToxiproxy(DynamicPropertyRegistry registry) {
		registry.add("exchange.base-url",
			() -> "http://" + toxiproxy.getHost() + ":" + toxiproxy.getMappedPort(PROXY_PORT));
	}

	@Autowired
	protected ExchangeRateClient client;

	@Autowired
	protected ExchangeRateService service;

	@BeforeEach
	void resetBetweenTests() throws IOException {
		toxiproxyClient.reset();
		upstream.resetAll();
		upstream.stubFor(get("/rates/USD").willReturn(okJson(USD)));
	}
}
