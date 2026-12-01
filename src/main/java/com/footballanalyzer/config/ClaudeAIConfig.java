package com.footballanalyzer.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Data
@Configuration
@ConfigurationProperties(prefix = "claude")
public class ClaudeAIConfig {
    private String apiKey;
    private String baseUrl;
    private String model;
    private Integer maxTokens;
    /** low | medium | high | xhigh | max — how hard Claude thinks; medium is the model default. */
    private String effort = "medium";
    /** USD per million input tokens, for cost logging (null = unknown). */
    private Double priceInputPerMtok;
    /** USD per million output tokens (thinking tokens count as output), for cost logging. */
    private Double priceOutputPerMtok;
}
