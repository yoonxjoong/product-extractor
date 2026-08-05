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

    @PostMapping(value = "/extract", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<Product>> extract(@RequestPart("image") Mono<FilePart> imagePart) {
        return imagePart
                .flatMap(productExtractionService::extractAndSave)
                .map(ResponseEntity::ok);
    }
}
