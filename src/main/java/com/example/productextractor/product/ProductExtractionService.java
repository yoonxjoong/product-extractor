package com.example.productextractor.product;

import com.example.productextractor.gemini.GeminiClient;
import com.example.productextractor.gemini.dto.ProductExtractionResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;

@Service
public class ProductExtractionService {

    private final GeminiClient geminiClient;
    private final ProductRepository productRepository;
    private final ObjectMapper objectMapper;

    public ProductExtractionService(GeminiClient geminiClient,
                                     ProductRepository productRepository,
                                     ObjectMapper objectMapper) {
        this.geminiClient = geminiClient;
        this.productRepository = productRepository;
        this.objectMapper = objectMapper;
    }

    public Mono<Product> extractAndSave(FilePart filePart) {
        String mimeType = resolveMimeType(filePart);

        // 업로드된 파일도 청크 단위 DataBuffer의 Flux로 들어온다(전체를 한 번에 안 읽음).
        // join()으로 전체를 모을 때까지도 이벤트루프 스레드는 블로킹되지 않는다 — 청크가
        // 도착할 때마다 콜백만 실행되고, 스레드는 그 사이 다른 요청을 처리할 수 있다.
        return DataBufferUtils.join(filePart.content())
                .map(this::toBytesAndRelease)
                .flatMap(imageBytes -> geminiClient.extractProductJson(imageBytes, mimeType))
                .flatMap(this::parseJson)
                .flatMap(this::save);
    }

    private byte[] toBytesAndRelease(DataBuffer buffer) {
        byte[] bytes = new byte[buffer.readableByteCount()];
        buffer.read(bytes);
        // Netty의 DataBuffer는 레퍼런스 카운팅되는 네이티브 메모리라 GC가 못 치운다.
        // 명시적으로 release() 안 하면 요청이 쌓일수록 off-heap 메모리가 계속 새어나간다.
        DataBufferUtils.release(buffer);
        return bytes;
    }

    private Mono<ProductExtractionResult> parseJson(String json) {
        try {
            return Mono.just(objectMapper.readValue(json, ProductExtractionResult.class));
        } catch (JsonProcessingException e) {
            return Mono.error(new IllegalStateException("Gemini 응답 JSON 파싱 실패: " + json, e));
        }
    }

    private Mono<Product> save(ProductExtractionResult result) {
        Product product = Product.builder()
                .name(result.name())
                .brand(result.brand())
                .category(result.category())
                .price(result.price())
                .description(result.description())
                .createdAt(Instant.now())
                .build();

        // Gemini 호출(느림)은 이미 끝난 뒤라 여기서부터가 실제 DB 트랜잭션 구간(SimpleJpaRepository의
        // 기본 @Transactional은 save() 호출 안에서만 짧게 걸린다) — 외부 API 대기 시간 동안엔
        // 커넥션/트랜잭션을 전혀 잡지 않는다.
        // JDBC는 blocking 호출이라 이벤트루프(Schedulers.parallel())에서 돌리면 그 스레드가 그대로
        // 막혀버린다. boundedElastic은 blocking 작업 전용으로 분리된, 상한이 있는 스레드풀이라
        // 이벤트루프와 완전히 격리된 채로 JDBC를 실행할 수 있다.
        return Mono.fromCallable(() -> productRepository.save(product))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private String resolveMimeType(FilePart filePart) {
        MediaType contentType = filePart.headers().getContentType();
        return contentType != null ? contentType.toString() : MediaType.IMAGE_JPEG_VALUE;
    }
}
