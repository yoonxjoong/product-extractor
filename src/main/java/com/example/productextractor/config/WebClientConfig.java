package com.example.productextractor.config;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.util.concurrent.TimeUnit;

@Configuration
public class WebClientConfig {

    @Bean
    public WebClient geminiWebClient(GeminiProperties properties) {
        // WebClient는 Netty 이벤트루프 위에서 동작하는 논블로킹 클라이언트라,
        // Gemini 응답을 기다리는 동안에도 이벤트루프 스레드는 다른 요청을 계속 처리할 수 있다.
        // RestTemplate 같은 blocking 클라이언트를 여기 쓰면 WebFlux를 쓰는 의미가 없어지고,
        // 이벤트루프 스레드 자체를 막아버려서 MVC의 스레드풀 고갈보다 더 치명적으로 번진다.
        //
        // ReadTimeoutHandler는 TCP 연결은 됐는데 Gemini가 응답 바이트를 안 보내는 상황을 막는
        // 전송 계층 타임아웃이다. GeminiClient의 TimeLimiter(리액티브 체인 레벨 타임아웃)와는
        // 역할이 다르다 — 이 값이 없으면 커넥션 자체는 살아있는 채로 무한 대기할 수 있다.
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
                .doOnConnected(conn -> conn.addHandlerLast(
                        new ReadTimeoutHandler(properties.timeoutSeconds(), TimeUnit.SECONDS)));

        return WebClient.builder()
                .baseUrl(properties.baseUrl())
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                // WebFlux 기본 in-memory 버퍼 한도는 256KB. base64 인코딩된 이미지를 실어 보내고
                // Gemini의 JSON 응답을 받으려면 기본값을 넘기기 쉬워서 늘려둔다(안 늘리면
                // DataBufferLimitException으로 실패).
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(10 * 1024 * 1024))
                .build();
    }
}
