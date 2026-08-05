package com.example.productextractor.product;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/products")
public class ProductExtractionController {

    private final ProductExtractionService productExtractionService;

    public ProductExtractionController(ProductExtractionService productExtractionService) {
        this.productExtractionService = productExtractionService;
    }

    // Mono<FilePart>로 받는 이유: WebFlux는 멀티파트 바디도 스트리밍으로 파싱한다.
    // FilePart를 바로 받으면 파싱이 끝날 때까지 스레드가 기다려야 하지만, Mono로 받으면
    // 파싱 완료 시점에 콜백이 이어지는 형태라 컨트롤러 진입부터 끝까지 블로킹 지점이 없다.
    @PostMapping(value = "/extract", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<Product>> extract(@RequestPart("image") Mono<FilePart> imagePart) {
        return imagePart
                .flatMap(productExtractionService::extractAndSave)
                .map(ResponseEntity::ok);
    }
}
