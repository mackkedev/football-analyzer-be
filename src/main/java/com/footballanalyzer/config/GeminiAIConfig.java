package com.footballanalyzer.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Data
@Configuration
@ConfigurationProperties(prefix = "gemini")
public class GeminiAIConfig {
    private String apiKey;
    private String baseUrl;
    private String model;
    private Integer maxTokens;
    /** USD per million input tokens, for cost logging (null = unknown). */
    private Double priceInputPerMtok;
    /** USD per million output tokens (thinking tokens count as output), for cost logging. */
    private Double priceOutputPerMtok;
}
