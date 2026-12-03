package com.example.lab.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

import com.example.lab.ExchangeRateService;
import com.example.lab.ExchangeRateUnavailableException;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
public class L4ScenarioTest {

	static final String SCENARIO = "일시 장애";
	static final String USD = """
		{"currency": "USD", "rate": 1380.5}
		""";

	@Autowired
	ExchangeRateService service;

	@Test
	void 첫_요청은_503_두번째는_성공하면_재시도로_복구된다() {
		stubFor(get("/rates/USD").inScenario(SCENARIO)
			.whenScenarioStateIs(Scenario.STARTED)
			.willReturn(serviceUnavailable())
			.willSetStateTo("복구됨"));

		stubFor(get("/rates/USD").inScenario(SCENARIO)
			.whenScenarioStateIs("복구됨")
			.willReturn(okJson(USD)));

		assertThat(service.getRate("USD").rate()).isEqualTo(1380.5);
		verify(2, getRequestedFor(urlEqualTo("/rates/USD")));
	}

	@Test
	void 장애가_두_번_이어지면_포기하고_그_다음_호출은_성공한다() {
		// STARTED -> 503 -> "2차 장애" -> 503 -> "복구됨 -> 200
		stubFor(get("/rates/USD").inScenario(SCENARIO)
			.whenScenarioStateIs(Scenario.STARTED)
			.willReturn(serviceUnavailable())
			.willSetStateTo("2차 장애"));
		stubFor(get("/rates/USD").inScenario(SCENARIO)
			.whenScenarioStateIs("2차 장애")
			.willReturn(serviceUnavailable())
			.willSetStateTo("복구됨"));
		stubFor(get("/rates/USD").inScenario(SCENARIO)
			.whenScenarioStateIs("복구됨")
			.willReturn(okJson(USD)));

		assertThatThrownBy(() -> service.getRate("USD"))
			.isInstanceOf(ExchangeRateUnavailableException.class);

		// 시나리오 상태는 서버에 남아 있으므로 다음 호출은 성공
		assertThat(service.getRate("USD").rate()).isEqualTo(1380.5);
		verify(3, getRequestedFor(urlEqualTo("/rates/USD")));
	}
}
