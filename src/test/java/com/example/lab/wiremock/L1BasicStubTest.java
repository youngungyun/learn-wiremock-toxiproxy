package com.example.lab.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.HttpClientErrorException;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

import com.example.lab.ExchangeRate;
import com.example.lab.ExchangeRateClient;

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
public class L1BasicStubTest {

	@Autowired
	ExchangeRateClient client;

	@Test
	void 스텁한_JSON을_받는다() {
		stubFor(get("/rates/USD")
			.willReturn(okJson(
				"""
					{"currency": "USD", "rate": 1380.5}
					"""
			)));

		var rate = client.getRate("USD");

		assertThat(rate).isEqualTo(new ExchangeRate("USD", 1380.5));
	}

	@Test
	void 경로_패턴으로_여러_요청에_응답한다() {
		stubFor(get(urlPathMatching("/rates/[A-Z]{3}"))
			.willReturn(aResponse()
				.withStatus(200)
				.withHeader("Content-Type", "application/json")
				.withBody(
					"""
					{"currency": "ANY", "rate": 1.0}
					"""
				)));

		assertThat(client.getRate("JPY").rate()).isEqualTo(1.0);
		assertThat(client.getRate("ANY").rate()).isEqualTo(1.0);
	}

	@Test
	void 일치하는_스텁이_없으면_404() {
		// 이전 테스트의 스텁은 자동으로 지워진 상태
		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(HttpClientErrorException.class);
	}
}
