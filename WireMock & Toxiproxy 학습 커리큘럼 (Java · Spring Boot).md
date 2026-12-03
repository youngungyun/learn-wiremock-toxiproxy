# WireMock & Toxiproxy 학습 커리큘럼 (Java · Spring Boot)

Nov 30, 2026 · @Yun

## 개요

8개 강의로 WireMock(HTTP 레벨 가짜 서버)과 Toxiproxy(TCP 레벨 장애 주입 프록시)를 익힙니다. 모든 실습은 **외부 환율 API를 호출하는 작은 Spring Boot 앱 하나**를 대상으로 하며, 강의마다 테스트 클래스 하나를 추가하는 방식입니다.

- **대상**: Spring Boot와 JUnit 5에 익숙하고, 외부 연동 테스트를 제대로 해 보고 싶은 Java 개발자
- **준비물**: JDK 25, Docker(Docker Desktop 등) — Toxiproxy는 컨테이너로 실행됩니다
- **단순화한 것**: 컨트롤러·DB·보안 없음, 재시도는 라이브러리 없이 for 문 2회, 타임아웃은 1초 고정

| 구성 요소 | 버전 | 비고 |
| --- | --- | --- |
| Java | 25 | LTS. Spring Boot 4.2는 Java 17\~27 지원 |
| [Spring Boot](https://spring.io/projects/spring-boot) | 4.2.0 | 2026-11-19 GA (Spring Framework 7.1) |
| Gradle | 9.x | Boot 4.2 자체 빌드는 9.9.1 사용 |
| [wiremock-spring-boot](https://wiremock.org/docs/spring-boot/) | 4.4.3 | 공식 Spring Boot 통합. 내부적으로 WireMock 3.13.2(Jetty 12) 사용 |
| [Testcontainers](https://java.testcontainers.org/modules/toxiproxy/) | 2.0.5 | Spring Boot BOM이 관리하므로 버전 생략 |
| [Toxiproxy](https://github.com/Shopify/toxiproxy/releases) 이미지 | 2.13.0 | `ghcr.io/shopify/toxiproxy:2.13.0` |

WireMock 4.x는 아직 beta이므로 안정판 3.13.2를 쓰는 공식 통합 라이브러리를 택했습니다.

**학습 순서**

1. 0단계 — 프로젝트와 테스트 대상 앱 만들기
2. 1강 — WireMock 기본 스텁
3. 2강 — 요청 검증(verify)과 재시도 횟수 확인
4. 3강 — 지연·연결 장애 응답(Fault)
5. 4강 — 시나리오로 상태가 바뀌는 응답 만들기
6. 5강 — Testcontainers로 Toxiproxy 띄우기
7. 6강 — latency·timeout toxic
8. 7강 — 연결 끊기(reset\_peer, 프록시 비활성화)
9. 8강 — 두 도구 조합과 비교

## 0단계. 프로젝트 준비

테스트 대상은 `GET /rates/{currency}`를 호출해 환율을 받아오는 앱입니다. 클라이언트는 HTTP만 담당하고, 서비스는 5xx와 네트워크 오류일 때만 최대 2회 시도합니다.

**디렉터리 구조**

```text
wiremock-toxiproxy-lab/
├── settings.gradle
├── build.gradle
└── src
    ├── main
    │   ├── java/com/example/lab
    │   │   ├── LabApplication.java
    │   │   ├── ExchangeRate.java
    │   │   ├── ExchangeRateClient.java
    │   │   ├── ExchangeRateService.java
    │   │   └── ExchangeRateUnavailableException.java
    │   └── resources/application.yml
    └── test/java/com/example/lab
        ├── wiremock
        │   ├── L1BasicStubTest.java
        │   ├── L2VerifyTest.java
        │   ├── L3FaultTest.java
        │   └── L4ScenarioTest.java
        └── toxiproxy
            ├── ToxiproxyTestSupport.java
            ├── L5ToxiproxySetupTest.java
            ├── L6LatencyTimeoutTest.java
            ├── L7ConnectionFailureTest.java
            └── L8CombinedTest.java
```

**settings.gradle**

```groovy
rootProject.name = 'wiremock-toxiproxy-lab'
```

**build.gradle**

```groovy
plugins {
    id 'java'
    id 'org.springframework.boot' version '4.2.0'
    id 'io.spring.dependency-management' version '1.1.7'
}

group = 'com.example'
version = '0.0.1'

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // RestClient + Jackson (Spring Boot 4의 모듈형 스타터)
    implementation 'org.springframework.boot:spring-boot-starter-restclient'

    testImplementation 'org.springframework.boot:spring-boot-starter-test'
    // WireMock 공식 Spring Boot 통합 (WireMock 3.13.2 포함)
    testImplementation 'org.wiremock.integrations:wiremock-spring-boot:4.4.3'
    // Toxiproxy 컨테이너 + toxiproxy-java 클라이언트 (버전은 Boot BOM이 관리)
    testImplementation 'org.testcontainers:testcontainers-toxiproxy'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}

tasks.named('test') {
    useJUnitPlatform()
}
```

**LabApplication.java**

```java
package com.example.lab;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class LabApplication {

    public static void main(String[] args) {
        SpringApplication.run(LabApplication.class, args);
    }
}
```

**ExchangeRate.java**

```java
package com.example.lab;

public record ExchangeRate(String currency, double rate) {
}
```

**ExchangeRateClient.java** — HTTP 호출만 담당합니다.

```java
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
```

**ExchangeRateService.java** — 5xx와 네트워크 오류만 재시도하고, 4xx는 그대로 던집니다.

```java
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
```

**ExchangeRateUnavailableException.java**

```java
package com.example.lab;

public class ExchangeRateUnavailableException extends RuntimeException {

    public ExchangeRateUnavailableException(String currency, Throwable cause) {
        super("환율 조회 실패: " + currency, cause);
    }
}
```

**application.yml** — `base-url`은 테스트에서 덮어씁니다.

```yaml
exchange:
  base-url: http://localhost:9999
  api-key: local-key

spring:
  http:
    clients:
      connect-timeout: 1s
      read-timeout: 1s
      imperative:
        factory: simple   # HttpURLConnection 기반. HTTP/1.1로 고정해 동작을 예측 가능하게
```

`factory: simple`을 지정한 이유: 지정하지 않으면 Spring Boot가 클래스패스에서 HTTP 클라이언트를 고르는데, 테스트에선 WireMock이 끌고 온 Jetty 클라이언트가 선택될 수 있어 운영과 다르게 동작합니다.

## WireMock 1\~4강

WireMock은 테스트 안에서 진짜 HTTP 서버를 띄우고, 어떤 요청에 어떤 응답을 줄지(스텁) 정하고, 실제로 어떤 요청이 왔는지(검증) 확인하는 도구입니다. 공식 통합을 쓰면 애너테이션 두 개로 준비가 끝납니다.

- `@EnableWireMock` — 테스트 컨텍스트와 함께 WireMock 서버를 랜덤 포트로 띄웁니다.
- `@ConfigureWireMock(baseUrlProperties = "exchange.base-url")` — 서버 주소를 앱 설정 키에 바로 넣어 줍니다. 앱 코드는 바뀔 필요가 없습니다.
- 테스트 메서드마다 스텁·요청 기록·시나리오가 자동 초기화되고, 정적 `WireMock.stubFor(...)`가 이 서버를 가리킵니다.

### 1강. 기본 스텁

목표: 요청 매칭(정확한 경로, 정규식)과 응답 정의(`okJson`, `aResponse`)를 익힙니다. 매칭되는 스텁이 없으면 WireMock은 404를 돌려줍니다.

**L1BasicStubTest.java**

```
package com.example.lab.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.lab.ExchangeRate;
import com.example.lab.ExchangeRateClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.HttpClientErrorException;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
class L1BasicStubTest {

    @Autowired
    ExchangeRateClient client;

    @Test
    void 스텁한_JSON을_받는다() {
        stubFor(get("/rates/USD")
                .willReturn(okJson("""

s                        {"currency": "USD", "rate": 1380.5}
                        """)));

        ExchangeRate rate = client.getRate("USD");

        assertThat(rate).isEqualTo(new ExchangeRate("USD", 1380.5));
    }

    @Test
    void 경로_패턴으로_여러_요청에_응답한다() {
        stubFor(get(urlPathMatching("/rates/[A-Z]{3}"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"currency": "ANY", "rate": 1.0}
                                """)));

        assertThat(client.getRate("JPY").rate()).isEqualTo(1.0);
        assertThat(client.getRate("EUR").rate()).isEqualTo(1.0);
    }

    @Test
    void 일치하는_스텁이_없으면_404() {
        // 이전 테스트의 스텁은 자동으로 지워진 상태
        assertThatThrownBy(() -> client.getRate("USD"))
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
```

포인트: `urlEqualTo`는 쿼리 문자열까지 비교하고, `urlPathEqualTo`/`urlPathMatching`은 경로만 비교합니다. `get("/rates/USD")`는 `get(urlEqualTo("/rates/USD"))`의 줄임입니다.

### 2강. 요청 검증

목표: "우리 앱이 외부에 무엇을 보냈는가"를 `verify`로 확인합니다. 헤더 검증, 재시도 횟수 검증, 매칭 실패 요청 찾기를 다룹니다.

**L2VerifyTest.java**

```java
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.lab.ExchangeRateService;
import com.example.lab.ExchangeRateUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.HttpClientErrorException;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

@SpringBootTest(properties = "exchange.api-key=test-key")
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
class L2VerifyTest {

    private static final String USD = """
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
                .isInstanceOf(HttpClientErrorException.NotFound.class);
        // 어떤 스텁에도 매칭되지 않은 요청 목록 (디버깅에 유용)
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
        stubFor(get("/rates/XXX").willReturn(notFound()));

        assertThatThrownBy(() -> service.getRate("XXX"))
                .isInstanceOf(HttpClientErrorException.NotFound.class);
        verify(1, getRequestedFor(urlEqualTo("/rates/XXX")));
    }
}
```

포인트: 스텁의 매칭 조건은 "이 요청이면 이렇게 응답"이고, `verify`는 "이런 요청이 N번 왔다"입니다. 스텁은 느슨하게, 검증은 구체적으로 쓰면 실패 메시지가 읽기 쉬워집니다. 매칭 실패 시 WireMock 로그에 가장 비슷한 스텁과의 차이(near miss)가 출력됩니다.

### 3강. 지연과 장애 응답

목표: `withFixedDelay`로 느린 응답을, `withFault`로 연결 수준 장애를 만듭니다. 앱의 read-timeout은 1초입니다.

**L3FaultTest.java**

```java
package com.example.lab.wiremock;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.lab.ExchangeRateClient;
import com.example.lab.ExchangeRateService;
import com.example.lab.ExchangeRateUnavailableException;
import com.github.tomakehurst.wiremock.http.Fault;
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

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
class L3FaultTest {

    private static final String USD = """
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

        // 타임아웃 1초 × 2회
        assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
    }
}
```

포인트

- 상태 코드 장애(5xx)는 `HttpServerErrorException`, 연결·타임아웃 장애는 `ResourceAccessException`으로 구분됩니다. 재시도 정책을 설계할 때 이 둘을 따로 봐야 합니다.
- `Fault`에는 `MALFORMED_RESPONSE_CHUNK`, `RANDOM_DATA_THEN_CLOSE`도 있지만, 응답 헤더를 받은 뒤 깨지므로 예외 종류가 클라이언트마다 달라집니다. 과제에서 직접 확인해 보세요.
- 연결 장애 테스트에서는 요청 횟수를 `verify`하지 않았습니다. `HttpURLConnection`은 재사용한 keep-alive 연결이 끊기면 GET을 조용히 한 번 더 보내므로 횟수가 달라질 수 있습니다.

### 4강. 시나리오(상태 기반 응답)

목표: 같은 요청에 호출 순서마다 다른 응답을 주어 "일시 장애 후 복구"를 재현합니다. 시나리오는 `Scenario.STARTED` 상태에서 시작하고, 스텁이 매칭될 때마다 `willSetStateTo`로 다음 상태로 넘어갑니다.

**L4ScenarioTest.java**

```java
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

import com.example.lab.ExchangeRateService;
import com.example.lab.ExchangeRateUnavailableException;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))
class L4ScenarioTest {

    private static final String SCENARIO = "일시 장애";
    private static final String USD = """
            {"currency": "USD", "rate": 1380.5}
            """;

    @Autowired
    ExchangeRateService service;

    @Test
    void 첨_요청은_503_두번째는_성공하면_재시도로_복구된다() {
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
        // STARTED → 503 → "2차 장애" → 503 → "복구됨" → 200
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
```

포인트: 시나리오 상태는 WireMock 서버에 저장되고 테스트 메서드마다 초기화됩니다. 테스트 중간에 상태를 직접 바꾸려면 `WireMock.setScenarioState("일시 장애", "복구됨")`을 씁니다.

## Toxiproxy 5\~7강

Toxiproxy는 앱과 외부 서버 사이에 끼워 넣는 TCP 프록시입니다. 프록시에 toxic(독)을 붙이면 지연, 데이터 차단, 연결 리셋 같은 **네트워크 장애**가 실제 소켓 수준에서 일어납니다. HTTP를 이해하지 않으므로 DB, Redis, Kafka 등 어떤 TCP 연결에도 쓸 수 있습니다.

이 커리큘럼의 구성은 다음과 같습니다. 1\~4강에서 익힌 WireMock을 "진짜 외부 API" 역할로 호스트에 띄우고, 앱은 Toxiproxy를 거쳐 그 API를 호출합니다.

```text
테스트 JVM(앱)  ──▶  Toxiproxy 컨테이너 :8666  ──▶  host.testcontainers.internal:<WireMock 포트>
                      (여기에 toxic을 붙임)            (호스트에서 실행 중인 WireMock)
```

### 5강. Testcontainers로 Toxiproxy 띄우기

목표: 컨테이너 시작, 프록시 생성, 앱 설정 연결까지의 준비 과정을 공통 클래스 하나로 만듭니다. 5\~8강의 테스트는 모두 이 클래스를 상속합니다.

핵심 순서는 세 단계입니다.

1. 호스트에서 WireMock을 먼저 시작합니다.
2. `Testcontainers.exposeHostPorts(port)`로 컨테이너가 호스트 포트에 접근하게 합니다. **컨테이너 시작 전에** 호출해야 합니다.
3. Toxiproxy를 시작하고 `createProxy(이름, 듣는 주소, 업스트림)`로 프록시를 만듭니다. 듣는 포트는 컨테이너가 미리 노출해 둔 8666\~8697 중 하나여야 합니다.

**ToxiproxyTestSupport.java**

```java
package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.example.lab.ExchangeRateClient;
import com.example.lab.ExchangeRateService;
import com.github.tomakehurst.wiremock.WireMockServer;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.Testcontainers;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

@SpringBootTest
abstract class ToxiproxyTestSupport {

    static final String TOXIPROXY_IMAGE = "ghcr.io/shopify/toxiproxy:2.13.0";
    static final int PROXY_PORT = 8666; // 컨테이너 안에서 프록시가 듣는 포트

    static final String USD = """
            {"currency": "USD", "rate": 1380.5}
            """;

    static final WireMockServer upstream = new WireMockServer(options().dynamicPort());
    static final ToxiproxyContainer toxiproxy = new ToxiproxyContainer(TOXIPROXY_IMAGE);
    static final ToxiproxyClient toxiproxyClient;
    static final Proxy proxy;

    // 싱글턴 패턴: JVM에서 한 번만 실행되고 모든 하위 테스트 클래스가 공유한다.
    // 컨테이너는 테스트 종료 후 Testcontainers(Ryuk)가 정리한다.
    static {
        upstream.start();                                   // 1) 가짜 외부 API
        Testcontainers.exposeHostPorts(upstream.port());    // 2) 컨테이너 → 호스트 접근 허용
        toxiproxy.start();                                  // 3) Toxiproxy 시작

        toxiproxyClient = new ToxiproxyClient(toxiproxy.getHost(), toxiproxy.getControlPort());
        try {
            proxy = toxiproxyClient.createProxy(
                    "exchange-api",
                    "0.0.0.0:" + PROXY_PORT,
                    "host.testcontainers.internal:" + upstream.port());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // 앱이 WireMock이 아니라 Toxiproxy 주소를 호출하게 한다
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
        toxiproxyClient.reset(); // 모든 toxic 제거 + 프록시 다시 활성화
        upstream.resetAll();
        upstream.stubFor(get("/rates/USD").willReturn(okJson(USD)));
    }
}
```

**L5ToxiproxySetupTest.java**

```java
package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import eu.rekawek.toxiproxy.Proxy;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

class L5ToxiproxySetupTest extends ToxiproxyTestSupport {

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
    void toxic이_없으면_프록시는_투명하다() {
        assertThat(client.getRate("USD").rate()).isEqualTo(1380.5);

        // 요청이 Toxiproxy를 지나 WireMock까지 도착했다
        upstream.verify(1, getRequestedFor(urlEqualTo("/rates/USD")));
    }
}
```

포인트: 이 프로젝트에서는 WireMock을 Spring 통합(`@EnableWireMock`)이 아니라 `WireMockServer`로 직접 띄웠습니다. 컨테이너보다 먼저 포트를 알아야 `exposeHostPorts`를 호출할 수 있기 때문입니다. 그래서 스텁도 정적 `stubFor`가 아니라 `upstream.stubFor`로 등록합니다.

### 6강. latency와 timeout toxic

목표: "느린 네트워크"와 "응답이 오지 않는 네트워크"를 만들고, 앱의 read-timeout(1초)과 어떻게 맞물리는지 봅니다.

- `latency(이름, 방향, ms)` — 지나가는 데이터를 지정 시간만큼 늦춥니다. `setJitter(ms)`로 흔들림을 더할 수 있습니다.
- `timeout(이름, 방향, ms)` — 데이터를 모두 버립니다. 0이면 연결을 닫지 않고 toxic이 제거될 때까지 붙잡아 둡니다.
- 방향: `DOWNSTREAM`은 서버→앱(응답), `UPSTREAM`은 앱→서버(요청)입니다.

**L6LatencyTimeoutTest.java**

```java
package com.example.lab.toxiproxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class L6LatencyTimeoutTest extends ToxiproxyTestSupport {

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
```

포인트: toxic은 이미 열려 있는 연결에도 즉시 적용되고, 제거하면 즉시 풀립니다. 그래서 "장애 중 → 복구" 흐름을 한 테스트 안에서 재현할 수 있습니다.

### 7강. 연결 끊기

목표: 연결이 강제로 끊기는 상황(`reset_peer`)과 외부 서버가 아예 내려간 상황(`proxy.disable()`)을 만듭니다.

**L7ConnectionFailureTest.java**

```java
package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.lab.ExchangeRateUnavailableException;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class L7ConnectionFailureTest extends ToxiproxyTestSupport {

    @Test
    void reset_peer는_연결을_RST로_끊는다() throws IOException {
        proxy.toxics().resetPeer("rst", ToxicDirection.DOWNSTREAM, 0);

        assertThatThrownBy(() -> client.getRate("USD"))
                .isInstanceOf(ResourceAccessException.class);
    }

    @Test
    void 프록시를_끄면_외부_API가_내려간_것과_같다() throws IOException {
        proxy.disable(); // 기존 연결을 닫고 더 이상 연결을 받지 않음

        assertThatThrownBy(() -> service.getRate("USD"))
                .isInstanceOf(ExchangeRateUnavailableException.class)
                .hasCauseInstanceOf(ResourceAccessException.class);

        // 요청은 WireMock까지 가지 못했다
        upstream.verify(0, getRequestedFor(urlEqualTo("/rates/USD")));
    }

    @Test
    void 프록시를_다시_켜면_복구된다() throws IOException {
        proxy.disable();
        assertThatThrownBy(() -> client.getRate("USD"))
                .isInstanceOf(ResourceAccessException.class);

        proxy.enable();

        assertThat(client.getRate("USD").rate()).isEqualTo(1380.5);
    }
}
```

포인트: `disable()` 상태에서 클라이언트가 받는 오류는 환경에 따라 다릅니다. Docker Desktop은 포트 포워딩 프록시가 연결을 받은 뒤 끊으므로 "Unexpected end of file"이, 리눅스 iptables 환경은 "Connection refused"가 나옵니다. 그래서 구체적인 원인 대신 `ResourceAccessException`까지만 검증했습니다.

## 8강. 두 도구 조합과 비교

같은 "타임아웃" 증상이라도 WireMock으로 만들면 요청이 서버에 **도착한 뒤** 응답이 늦는 것이고, Toxiproxy `UPSTREAM` timeout으로 만들면 요청이 서버에 **도착하지 못한** 것입니다. 첫 두 테스트가 이 차이를 `upstream.verify` 횟수로 보여 주고, 마지막 테스트는 두 도구를 함께 써서 "느린 네트워크 + 일시적 503"을 재현합니다.

**L8CombinedTest.java**

```java
package com.example.lab.toxiproxy;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class L8CombinedTest extends ToxiproxyTestSupport {

    @Test
    void HTTP_레벨_타임아웃_WireMock_요청은_서버에_도착했다() {
        upstream.stubFor(get("/rates/USD").willReturn(okJson(USD).withFixedDelay(1_500)));

        assertThatThrownBy(() -> client.getRate("USD"))
                .isInstanceOf(ResourceAccessException.class)
                .hasRootCauseInstanceOf(SocketTimeoutException.class);

        upstream.verify(1, getRequestedFor(urlEqualTo("/rates/USD")));
    }

    @Test
    void 네트워크_레벨_타임아웃_Toxiproxy_요청은_서버에_도착하지_못했다() throws IOException {
        // 앱 → 서버 방향 데이터를 버린다
        proxy.toxics().timeout("drop-request", ToxicDirection.UPSTREAM, 0);

        assertThatThrownBy(() -> client.getRate("USD"))
                .isInstanceOf(ResourceAccessException.class)
                .hasRootCauseInstanceOf(SocketTimeoutException.class);

        upstream.verify(0, getRequestedFor(urlEqualTo("/rates/USD")));
    }

    @Test
    void 느린_네트워크와_일시적_503이_겹쳐도_재시도로_복구된다() throws IOException {
        // HTTP 레벨 (WireMock): 첫 요청 503, 다음 요청 200
        upstream.resetAll();
        upstream.stubFor(get("/rates/USD").inScenario("flaky")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(serviceUnavailable())
                .willSetStateTo("ok"));
        upstream.stubFor(get("/rates/USD").inScenario("flaky")
                .whenScenarioStateIs("ok")
                .willReturn(okJson(USD)));

        // 네트워크 레벨 (Toxiproxy): 모든 응답 300ms 지연
        proxy.toxics().latency("slow-network", ToxicDirection.DOWNSTREAM, 300);

        long start = System.nanoTime();
        assertThat(service.getRate("USD").rate()).isEqualTo(1380.5);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofMillis(600)); // 300ms × 2회
        upstream.verify(2, getRequestedFor(urlEqualTo("/rates/USD")));
    }
}
```

포인트: 운영에서 "응답이 안 온다"는 신고만으로는 요청이 처리됐는지 알 수 없습니다. 결제처럼 중복 처리가 위험한 API라면, 요청이 도착한 경우(WireMock 지연)와 도착하지 못한 경우(Toxiproxy UPSTREAM)를 모두 테스트해 재시도가 안전한지 확인해야 합니다.

## 정리

HTTP 의미(상태 코드, 헤더, 본문, 호출 횟수)가 중요하면 WireMock을, 프로토콜과 무관한 네트워크 품질(지연, 끊김, 패킷 유실)이 중요하면 Toxiproxy를 씁니다.

| 항목 | WireMock | Toxiproxy |
| --- | --- | --- |
| 동작 계층 | HTTP | TCP |
| 대상 | HTTP API | 모든 TCP 연결 (DB, Redis, Kafka, HTTP 등) |
| 응답 내용 제어 | 가능 (상태 코드, 헤더, JSON) | 불가 (진짜 서버의 응답을 그대로 전달) |
| 엔드포인트별 장애 | 가능 (URL·헤더 매칭) | 불가 (프록시 단위로 전체 적용) |
| 요청 검증 | `verify`로 횟수·내용 검증 | 없음 |
| 지연 | `withFixedDelay` (응답 단위) | `latency` (데이터 단위, 방향 지정) |
| 연결 장애 | `Fault` (응답 시점) | `reset_peer`, `timeout`, `bandwidth`, `disable()` |
| 실행 방식 | 테스트 JVM 안 (Docker 불필요) | 컨테이너 (Docker 필요) |

**실습 과제**

- [ ] 1강: 쿼리 파라미터가 있는 `GET /rates?base=KRW`를 클라이언트에 추가하고 `withQueryParam`으로 스텁해 보기
- [ ] 2강: `@InjectWireMock WireMockServer`를 주입받아 `getAllServeEvents()`로 요청 기록을 직접 꺼내 보기
- [ ] 3강: `MALFORMED_RESPONSE_CHUNK`, `RANDOM_DATA_THEN_CLOSE`가 어떤 예외로 나타나는지 확인하고, 서비스가 이것도 재시도하도록 바꿀지 판단하기
- [ ] 4강: "200 → 503 → 200" 순서의 시나리오를 만들고 서비스를 세 번 호출해 결과를 검증하기
- [ ] 6강: `bandwidth` toxic(KB/s)으로 큰 응답 본문(예: 500KB)을 느리게 받아 타임아웃을 유발해 보기
- [ ] 7강: `slow_close` toxic을 써 보고 다른 toxic과 무엇이 다른지 정리하기
- [ ] 8강: 재시도 사이에 200ms 대기를 넣고, 8강 테스트의 기대 소요 시간을 고치기

**참고 사항**

- 이 문서의 코드는 작성 환경에서 Maven Central과 Docker 접근이 막혀 있어 직접 빌드·실행하지 못했습니다. 각 라이브러리의 소스(2026-11 기준)로 API 시그니처와 설정 키를 확인했습니다.
- WireMock 4.x는 beta입니다. 정식 출시 후에는 wiremock-spring-boot도 4.x 기반으로 바뀔 수 있으니 버전을 다시 확인하세요.

**Sources**

- [WireMock Spring Boot Integration](https://wiremock.org/docs/spring-boot/)
- [wiremock-spring-boot (GitHub)](https://github.com/wiremock/wiremock-spring-boot)
- [wiremock-spring-boot (Maven Central)](https://central.sonatype.com/artifact/org.wiremock.integrations/wiremock-spring-boot)
- [WireMock v4 Beta](https://wiremock.org/docs/v4/)
- [Testcontainers Toxiproxy Module](https://java.testcontainers.org/modules/toxiproxy/)
- [Toxiproxy Releases](https://github.com/Shopify/toxiproxy/releases)
- [toxiproxy-java](https://github.com/trekawek/toxiproxy-java)
- [Spring Boot 4.2 System Requirements](https://docs.spring.io/spring-boot/4.2/system-requirements.html)
- [Spring Boot 4.2 GA 정리 (marmo.dev)](https://www.marmo.dev/spring-boot-4-2/)

## 배운 내용 정리

WireMock은 "외부 API가 무엇을 응답하는가"를, Toxiproxy는 "그 응답이 네트워크를 어떻게 지나오는가"를 통제합니다. 앱 코드는 둘 다 모르고, 테스트가 `exchange.base-url`만 바꿔 끼웁니다.

**WireMock (1\~4강)**

- 설정: `wiremock-spring-boot` 의존성 + `@EnableWireMock(@ConfigureWireMock(baseUrlProperties = "exchange.base-url"))`. 테스트 시작 시 랜덤 포트로 서버가 뜨고 그 주소가 앱 설정에 주입됩니다.
- 스텁: `stubFor(get(...).willReturn(...))`로 요청별 응답을 정합니다. 매칭되는 스텁이 없으면 404입니다.
- 검증: `verify(n, getRequestedFor(...))`로 앱이 보낸 요청의 횟수와 헤더를 확인합니다. 재시도 정책(5xx는 재시도, 4xx는 안 함)을 여기서 검증했습니다.
- 장애: `withFixedDelay`는 응답 지연, `withFault`는 연결 리셋·빈 응답 같은 연결 장애입니다.
- 시나리오: `inScenario` + `willSetStateTo`로 "첫 요청 503, 다음 요청 200"처럼 호출 순서마다 다른 응답을 만듭니다.
- 테스트 메서드마다 스텁·요청 기록·시나리오가 자동 초기화됩니다.

**Toxiproxy (5\~7강)**

- 구조: 앱 → Toxiproxy 컨테이너(:8666) → 호스트의 WireMock. 컨테이너가 호스트에 닿도록 컨테이너 시작 **전에** `Testcontainers.exposeHostPorts(...)`를 호출합니다.
- 세 객체의 역할
  - `ToxiproxyContainer`: Docker로 Toxiproxy 서버를 띄우고, 호스트 쪽 주소와 매핑 포트를 알려 줍니다.
  - `ToxiproxyClient`: 컨트롤 포트(8474)의 관리 API로 프록시를 만들고(`createProxy`) 초기화합니다(`reset`).
  - `Proxy`: 실제 트래픽이 지나는 통로 하나. 여기에 toxic을 붙이거나 `disable()`/`enable()`합니다.
- 포트 두 종류: 컨트롤 포트(8474)는 명령용, 프록시 포트(8666)는 트래픽용입니다. Docker가 둘 다 랜덤 호스트 포트로 매핑하므로 `getControlPort()`, `getMappedPort(8666)`으로 실제 번호를 받습니다.
- 방향: `DOWNSTREAM`은 서버 → 앱(응답), `UPSTREAM`은 앱 → 서버(요청)입니다.
- toxic 종류: `latency`(지연), `timeout`(데이터 차단, 0이면 무한), `reset_peer`(RST로 끊기), `disable()`(서버 다운과 같음). toxic은 붙이는 즉시 적용되고 지우는 즉시 풀립니다.
- 공통 준비 클래스는 static 블록으로 컨테이너를 JVM당 한 번만 띄우고, `@BeforeEach`에서 `reset()`으로 테스트 간 상태를 지웁니다.

**조합과 비교 (8강)**

- 같은 타임아웃이라도 WireMock 지연은 요청이 서버에 **도착한 뒤** 응답이 늦는 것이고(`verify` 1회), Toxiproxy `UPSTREAM` timeout은 요청이 **도착하지 못한** 것입니다(`verify` 0회). 결제처럼 중복 처리가 위험한 API는 두 경우를 모두 테스트해야 합니다.
- 두 도구를 함께 쓰면 "느린 네트워크 + 일시적 503" 같은 복합 장애를 재현할 수 있습니다.

**앱 쪽에서 확인한 것**

- 5xx는 `HttpServerErrorException`, 타임아웃·연결 오류는 `ResourceAccessException`으로 구분됩니다. 재시도는 이 두 경우에만 걸었습니다.
- 타임아웃은 `spring.http.clients.connect-timeout` / `read-timeout`으로 설정하고, 테스트에서 클라이언트가 바뀌지 않게 `imperative.factory: simple`로 고정했습니다.
