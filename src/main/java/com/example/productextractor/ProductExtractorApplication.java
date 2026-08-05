package com.example.productextractor;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ProductExtractorApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProductExtractorApplication.class, args);
    }
}
