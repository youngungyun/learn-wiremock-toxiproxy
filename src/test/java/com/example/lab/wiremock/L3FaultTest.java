package com.example.lab.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.SocketTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.ResourceAccessException;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

import com.example.lab.ExchangeRateClient;
import com.example.lab.ExchangeRateService;
import com.example.lab.ExchangeRateUnavailableException;
import com.github.tomakehurst.wiremock.http.Fault;

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
public class L3FaultTest {

	static final String USD = """
		{"currency": "USD", "rate": 1380.5}
		""";

	@Autowired
	ExchangeRateClient client;

	@Autowired
	ExchangeRateService service;

	@Test
	void 타임아웃보다_빠르면_느려도_성공한다() {
		stubFor(get("/rates/USD").willReturn(okJson(USD).withFixedDelay(300)));

		long start = System.nanoTime();
		assertThat(client.getRate("USD").rate()).isEqualTo(1380.5);
		Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

		assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofMillis(300));
	}

	@Test
	void 응답이_읽기_타임아웃보다_늦으면_실패한다() {
		stubFor(get("/rates/USD").willReturn(okJson(USD).withFixedDelay(1_500)));

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class)
			.hasRootCauseInstanceOf(SocketTimeoutException.class);
	}

	@ParameterizedTest
	@EnumSource(value = Fault.class, names = {"CONNECTION_RESET_BY_PEER", "EMPTY_RESPONSE"})
	void 연결_수준_장애는_ResourceAccessException이_된다(Fault fault) {
		stubFor(get("/rates/USD").willReturn(aResponse().withFault(fault)));

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class);
	}

	@Test
	void 서비스는_타임아웃을_재시도한_뒤_포기한다() {
		stubFor(get("/rates/USD").willReturn(okJson(USD).withFixedDelay(1_500)));

		long start = System.nanoTime();
		assertThatThrownBy(() -> service.getRate("USD"))
			.isInstanceOf(ExchangeRateUnavailableException.class)
			.hasCauseInstanceOf(ResourceAccessException.class);
		Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

		// 타임아웃 1초 x 2회
		assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
	}
}
