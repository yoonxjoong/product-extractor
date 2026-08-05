package com.example.productextractor.gemini.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record GeminiGenerateContentRequest(
        List<Content> contents,
        GenerationConfig generationConfig
) {

    public record Content(List<Part> parts) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Part(
            String text,
            @JsonProperty("inline_data") InlineData inlineData
    ) {
        public static Part ofText(String text) {
            return new Part(text, null);
        }

        public static Part ofImage(String mimeType, String base64Data) {
            return new Part(null, new InlineData(mimeType, base64Data));
        }
    }

    public record InlineData(
            @JsonProperty("mime_type") String mimeType,
            String data
    ) {
    }

    public record GenerationConfig(
            @JsonProperty("response_mime_type") String responseMimeType
    ) {
    }
}
