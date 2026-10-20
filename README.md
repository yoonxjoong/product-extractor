# Product Extractor

> 상품 사진 한 장을 올리면 **Gemini API**가 상품명 · 브랜드 · 카테고리 · 가격 · 설명을 추출해 저장하는 API
>
> 느리고 불안정한 외부 AI API를 **WebFlux 논블로킹**으로 호출하고, **Resilience4j**로 장애가 서비스 전체로 번지지 않도록 막는 데 집중했습니다.

<br>

## 기술 스택

| 구분 | 사용 기술 |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 3.3, Spring WebFlux, WebClient (Reactor Netty) |
| Resilience | Resilience4j (CircuitBreaker, TimeLimiter, Bulkhead), Spring Boot Actuator |
| Persistence | Spring Data JPA, PostgreSQL 16 |
| External API | Google Gemini (`gemini-2.0-flash`) |

<br>

## 처리 흐름

```
POST /api/products/extract (multipart image)
  → 이미지 청크를 논블로킹으로 모음 (DataBufferUtils.join)
  → Gemini 호출: CircuitBreaker → TimeLimiter → Bulkhead → WebClient
  → JSON 응답 파싱
  → JPA 저장: boundedElastic 스레드에서 실행
  → 저장된 Product 반환
```

<br>

## 기술적 고민

### 1. 외부 API 대기 시간 동안 스레드를 잡지 않기

- AI API는 응답이 수 초씩 걸립니다.
- MVC와 `RestTemplate`으로 호출하면 요청 하나가 그동안 스레드 하나를 붙잡습니다. 요청이 몰리면 스레드 풀이 고갈됩니다.
- **WebClient**는 Netty 이벤트 루프 위에서 동작하므로, 응답을 기다리는 동안 그 스레드가 다른 요청을 처리합니다.
- 컨트롤러도 `Mono<FilePart>`로 받아서 멀티파트 파싱부터 응답까지 블로킹 지점이 없습니다.

### 2. 블로킹 JDBC를 이벤트 루프에서 격리

- JPA(JDBC)는 블로킹 API입니다. 이벤트 루프에서 호출하면 이벤트 루프 자체가 멈춥니다.
- 그래서 `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`으로 **블로킹 전용 스레드 풀**에서 실행합니다.
- Hikari 커넥션 풀(20)은 boundedElastic 스레드 수보다 작게 잡아 DB 커넥션이 고갈되지 않게 했습니다.
- Gemini 호출이 끝난 뒤에만 짧게 트랜잭션을 잡습니다. **외부 API를 기다리는 동안에는 DB 커넥션을 쥐고 있지 않습니다.**

### 3. Resilience4j 합성 순서

```java
.transformDeferred(BulkheadOperator.of(bulkhead))
.transformDeferred(TimeLimiterOperator.of(timeLimiter))
.transformDeferred(CircuitBreakerOperator.of(circuitBreaker));
```

- 마지막에 적용한 연산자가 가장 바깥에서 동작합니다. 그래서 실제 순서는 **CircuitBreaker → TimeLimiter → Bulkhead → 호출**이고, Resilience4j 기본 합성 순서와 같습니다.
- 회로가 OPEN이면 그 아래 단계는 모두 건너뛰고 즉시 거절합니다.
- TimeLimiter의 `TimeoutException`이 CircuitBreaker까지 올라가 **실패로 집계**됩니다. 그래서 에러는 없고 느리기만 한 장애도 회로를 열 수 있습니다. 순서가 반대면 이 집계가 깨집니다.

| 설정 | 값 | 의도 |
|---|---|---|
| CircuitBreaker | 최근 20건 중 실패율 50% 이상이면 OPEN, 15초 뒤 HALF_OPEN | 장애 난 API에 계속 요청하지 않기 |
| TimeLimiter | 20초 | 리액티브 체인 수준 타임아웃 |
| Bulkhead | 동시 10건, 대기 0 | Gemini 호출이 몰려도 다른 기능까지 느려지지 않게 격리 |

### 4. 타임아웃을 계층별로 나누기

| 계층 | 설정 | 막는 상황 |
|---|---|---|
| TCP 연결 | `CONNECT_TIMEOUT_MILLIS` 5초 | 연결 자체가 안 됨 |
| 전송 | `ReadTimeoutHandler` | 연결은 됐는데 응답 바이트가 오지 않음 |
| 리액티브 체인 | Resilience4j TimeLimiter | 전체 호출이 너무 오래 걸림 |

### 5. Netty 버퍼 메모리 누수 방지

- Netty `DataBuffer`는 참조 카운트로 관리하는 off-heap 메모리라서 GC가 회수하지 않습니다.
- 바이트로 복사한 직후 `DataBufferUtils.release()`로 직접 해제합니다.
- WebFlux 기본 인메모리 버퍼 한도(256KB)는 base64 이미지를 담기에 작아서 10MB로 늘렸습니다.

### 6. 장애 유형별 HTTP 상태 코드

| 예외 | 상태 코드 | 의미 |
|---|---|---|
| `CallNotPermittedException` | 503 | 회로 OPEN, 잠시 후 재시도 |
| `BulkheadFullException` | 429 | 동시 호출 한도 초과 |
| `TimeoutException` | 504 | Gemini 응답 지연 |
| `GeminiApiException` | 502 | Gemini가 오류 응답 |
| `IllegalStateException` | 422 | 응답 JSON 파싱 실패 |

<br>

## 실행 방법

```bash
# PostgreSQL 실행 (로컬 포트 5434)
docker compose up -d

# Gemini API 키 설정 후 실행
export GEMINI_API_KEY=your-key
./gradlew bootRun

# 상품 이미지 추출
curl -F "image=@product.jpg" http://localhost:8080/api/products/extract

# 서킷 브레이커, 벌크헤드 상태 확인
curl http://localhost:8080/actuator/circuitbreakers
curl http://localhost:8080/actuator/bulkheads
```

<br>

## 개선할 점

- [ ] API 키를 쿼리 파라미터 대신 `x-goog-api-key` 헤더로 전달
- [ ] 장애 시나리오 테스트 (WireMock으로 지연·5xx 주입 후 회로 상태 검증)
- [ ] R2DBC로 바꿔 DB 접근까지 논블로킹으로 만들고 차이 비교
