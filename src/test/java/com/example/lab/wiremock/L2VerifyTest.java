package com.example.lab.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.findUnmatchedRequests;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.HttpClientErrorException;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

import com.example.lab.ExchangeRateService;
import com.example.lab.ExchangeRateUnavailableException;

@SpringBootTest(properties = "exchange.api-key=test-key")
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
public class L2VerifyTest {

	static final String USD = """
		{"currency": "USD", "rate": 1380.5}
		""";

	@Autowired
	ExchangeRateService service;

	@Test
	void API_키_헤더를_보냈는지_검증한다() {
		stubFor(get("/rates/USD").willReturn(okJson(USD)));

		service.getRate("USD");

		verify(1, getRequestedFor(urlEqualTo("/rates/USD"))
			.withHeader("X-API-KEY", equalTo("test-key")));
	}

	@Test
	void 헤더_조건이_다르면_스텁이_매칭되지_않는다() {
		stubFor(get("/rates/USD")
			.withHeader("X-API-KEY", equalTo("wrong-key"))
			.willReturn(okJson(USD)));

		assertThatThrownBy(() -> service.getRate("USD"))
			.isInstanceOf(HttpClientErrorException.class);

		assertThat(findUnmatchedRequests()).hasSize(1);
	}

	@Test
	void 서버_오류_500이면_한_번_재시도한다() {
		stubFor(get("/rates/USD").willReturn(serverError()));

		assertThatThrownBy(() -> service.getRate("USD"))
			.isInstanceOf(ExchangeRateUnavailableException.class);

		verify(2, getRequestedFor(urlEqualTo("/rates/USD")));
	}

	@Test
	void 클라이언트_오류_404는_재시도하지_않는다() {
		stubFor(get("/rates/USD").willReturn(notFound()));

		assertThatThrownBy(() -> service.getRate("XXX"))
			.isInstanceOf(HttpClientErrorException.NotFound.class);
		verify(1, getRequestedFor(urlEqualTo("/rates/XXX")));
	}
}
