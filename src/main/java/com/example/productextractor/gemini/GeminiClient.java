package com.example.productextractor.gemini;

import com.example.productextractor.config.GeminiProperties;
import com.example.productextractor.gemini.dto.GeminiGenerateContentRequest;
import com.example.productextractor.gemini.dto.GeminiGenerateContentRequest.Content;
import com.example.productextractor.gemini.dto.GeminiGenerateContentRequest.GenerationConfig;
import com.example.productextractor.gemini.dto.GeminiGenerateContentRequest.Part;
import com.example.productextractor.gemini.dto.GeminiGenerateContentResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.reactor.timelimiter.TimeLimiterOperator;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.Base64;
import java.util.List;

@Component
public class GeminiClient {

    private static final String EXTRACTION_PROMPT = """
            이미지 속 상품을 분석해서 아래 JSON 스키마와 정확히 같은 키만 사용해서 응답해.
            설명 문구나 코드블록 없이 JSON 객체 하나만 반환해.
            {"name": string, "brand": string, "category": string, "price": number, "description": string}
            가격을 알 수 없으면 price는 null로 채워.
            """;

    private final WebClient geminiWebClient;
    private final GeminiProperties properties;
    private final CircuitBreaker circuitBreaker;
    private final TimeLimiter timeLimiter;

    public GeminiClient(WebClient geminiWebClient,
                         GeminiProperties properties,
                         CircuitBreakerRegistry circuitBreakerRegistry,
                         TimeLimiterRegistry timeLimiterRegistry) {
        this.geminiWebClient = geminiWebClient;
        this.properties = properties;
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker("gemini");
        this.timeLimiter = timeLimiterRegistry.timeLimiter("gemini");
    }

    public Mono<String> extractProductJson(byte[] imageBytes, String mimeType) {
        GeminiGenerateContentRequest request = buildRequest(imageBytes, mimeType);

        return geminiWebClient.post()
                .uri(uriBuilder -> uriBuilder
                        .path("/v1beta/models/{model}:generateContent")
                        .queryParam("key", properties.apiKey())
                        .build(properties.model()))
                .bodyValue(request)
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::mapErrorResponse)
                .bodyToMono(GeminiGenerateContentResponse.class)
                .flatMap(this::extractText)
                .transformDeferred(TimeLimiterOperator.of(timeLimiter))
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker));
    }

    private Mono<? extends Throwable> mapErrorResponse(ClientResponse response) {
        return response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .map(body -> new GeminiApiException("Gemini API 오류: " + response.statusCode() + " " + body));
    }

    private Mono<String> extractText(GeminiGenerateContentResponse response) {
        return Mono.justOrEmpty(response.candidates())
                .filter(candidates -> !candidates.isEmpty())
                .map(candidates -> candidates.get(0))
                .mapNotNull(candidate -> candidate.content())
                .mapNotNull(content -> content.parts())
                .filter(parts -> !parts.isEmpty())
                .map(parts -> parts.get(0).text())
                .switchIfEmpty(Mono.error(new GeminiApiException("Gemini 응답에 후보가 없음: " + response)));
    }

    private GeminiGenerateContentRequest buildRequest(byte[] imageBytes, String mimeType) {
        String base64Image = Base64.getEncoder().encodeToString(imageBytes);
        Content content = new Content(List.of(
                Part.ofText(EXTRACTION_PROMPT),
                Part.ofImage(mimeType, base64Image)
        ));
        GenerationConfig generationConfig = new GenerationConfig("application/json");
        return new GeminiGenerateContentRequest(List.of(content), generationConfig);
    }
}
