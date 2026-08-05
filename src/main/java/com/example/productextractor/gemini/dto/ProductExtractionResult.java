package com.example.productextractor.gemini.dto;

public record ProductExtractionResult(
        String name,
        String brand,
        String category,
        Long price,
        String description
) {
}
