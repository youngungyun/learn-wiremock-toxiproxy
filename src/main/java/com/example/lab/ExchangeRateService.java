package com.example.lab;

import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

@Service
public class ExchangeRateService {

	static final int MAX_ATTEMPTS = 2;

	private final ExchangeRateClient client;

	public ExchangeRateService(ExchangeRateClient client) {
		this.client = client;
	}

	public ExchangeRate getRate(String currency) {
		RestClientException lastError = null;
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try {
				return client.getRate(currency);
			} catch (HttpServerErrorException | ResourceAccessException e) {
				lastError = e; // 5xx, 타임아웃, 연결 오류만 재시도
			}
		}
		throw new ExchangeRateUnavailableException(currency, lastError);
	}
}