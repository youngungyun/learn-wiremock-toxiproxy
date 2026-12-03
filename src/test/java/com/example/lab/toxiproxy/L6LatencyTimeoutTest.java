package com.example.lab.toxiproxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import eu.rekawek.toxiproxy.model.ToxicDirection;

public class L6LatencyTimeoutTest extends ToxiproxyTestSupport {

	@Test
	void 작은_지연은_느려질_뿐_성공한다() throws IOException {
		proxy.toxics().latency("slow", ToxicDirection.DOWNSTREAM, 300);

		long start = System.nanoTime();
		assertThat(client.getRate("USD").rate()).isEqualTo(1380.5);
		Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

		assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofMillis(300));
	}

	@Test
	void 지연이_읽기_타임아웃을_넘으면_실패한다() throws IOException {
		proxy.toxics().latency("very-slow", ToxicDirection.DOWNSTREAM, 1_500);

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class)
			.hasRootCauseInstanceOf(SocketTimeoutException.class);
	}

	@Test
	void timeout_toxic은_응답을_삼켜서_타임아웃을_낸다() throws IOException {
		proxy.toxics().timeout("black-hole", ToxicDirection.DOWNSTREAM, 0);

		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class)
			.hasRootCauseInstanceOf(SocketTimeoutException.class);
	}

	@Test
	void toxic을_제거하면_바로_정상화된다() throws IOException {
		proxy.toxics().timeout("black-hole", ToxicDirection.DOWNSTREAM, 0);
		assertThatThrownBy(() -> client.getRate("USD"))
			.isInstanceOf(ResourceAccessException.class);

		proxy.toxics().get("black-hole").remove();

		assertThat(client.getRate("USD").rate()).isEqualTo(1380.5);
	}
}
