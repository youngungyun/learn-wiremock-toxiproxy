package com.example.lab;

public class ExchangeRateUnavailableException extends RuntimeException {

	public ExchangeRateUnavailableException(String currency, Throwable cause) {
		super("환율 조회 실패: " + currency, cause);
	}
}