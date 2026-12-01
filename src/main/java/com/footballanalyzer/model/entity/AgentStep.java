package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One step of an agent run: a model turn (LLM) or a tool call (TOOL). */
@Entity
@Table(name = "agent_step")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AgentStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private Long runId;

    @Column(name = "seq", nullable = false)
    private Integer seq;

    /** LLM | TOOL */
    @Column(name = "step_type", nullable = false, length = 10)
    private String stepType;

    @Column(name = "tool", length = 40)
    private String tool;

    @Column(name = "input_json", columnDefinition = "TEXT")
    private String inputJson;

    /** Tool answer or model text, truncated. */
    @Column(name = "output_text", columnDefinition = "TEXT")
    private String outputText;

    @Builder.Default
    @Column(name = "is_error", nullable = false)
    private Boolean isError = false;

    @Builder.Default
    @Column(name = "duration_ms", nullable = false)
    private Long durationMs = 0L;

    @Builder.Default
    @Column(name = "input_tokens", nullable = false)
    private Long inputTokens = 0L;

    @Builder.Default
    @Column(name = "output_tokens", nullable = false)
    private Long outputTokens = 0L;

    @Builder.Default
    @Column(name = "cost_usd", nullable = false, precision = 10, scale = 4)
    private BigDecimal costUsd = BigDecimal.ZERO;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
