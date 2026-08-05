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

        return DataBufferUtils.join(filePart.content())
                .map(this::toBytesAndRelease)
                .flatMap(imageBytes -> geminiClient.extractProductJson(imageBytes, mimeType))
                .flatMap(this::parseJson)
                .flatMap(this::save);
    }

    private byte[] toBytesAndRelease(DataBuffer buffer) {
        byte[] bytes = new byte[buffer.readableByteCount()];
        buffer.read(bytes);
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

        // Gemini 호출(느림)은 이미 끝난 뒤라 여기서부터가 실제 DB 트랜잭션 구간.
        // JDBC는 blocking이므로 이벤트루프를 막지 않게 boundedElastic에서 실행.
        return Mono.fromCallable(() -> productRepository.save(product))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private String resolveMimeType(FilePart filePart) {
        MediaType contentType = filePart.headers().getContentType();
        return contentType != null ? contentType.toString() : MediaType.IMAGE_JPEG_VALUE;
    }
}
