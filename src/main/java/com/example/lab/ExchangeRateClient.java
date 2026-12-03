package com.example.lab;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class ExchangeRateClient {

	private final RestClient restClient;

	public ExchangeRateClient(RestClient.Builder builder,
		@Value("${exchange.base-url}") String baseUrl,
		@Value("${exchange.api-key}") String apiKey) {
		this.restClient = builder
			.baseUrl(baseUrl)
			.defaultHeader("X-API-KEY", apiKey)
			.build();
	}

	public ExchangeRate getRate(String currency) {
		return restClient.get()
			.uri("/rates/{currency}", currency)
			.retrieve()
			.body(ExchangeRate.class);
	}
}
