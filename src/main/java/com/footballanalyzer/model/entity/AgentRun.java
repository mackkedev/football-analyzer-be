package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One Stryktipset agent run: FULL (Friday), CHECK (Saturday) or SETTLE (Sunday). */
@Entity
@Table(name = "agent_run")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AgentRun {

    public enum Kind { FULL, CHECK, SETTLE }

    public enum Status { RUNNING, DONE, FAILED, ABORTED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id")
    private Long drawId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 10)
    private Kind kind;

    /** SCHEDULED | MANUAL */
    @Column(name = "trigger", nullable = false, length = 10)
    private String trigger;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 10)
    private Status status;

    @Column(name = "model", length = 80)
    private String model;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    @Builder.Default
    @Column(name = "input_tokens", nullable = false)
    private Long inputTokens = 0L;

    @Builder.Default
    @Column(name = "output_tokens", nullable = false)
    private Long outputTokens = 0L;

    @Builder.Default
    @Column(name = "cost_usd", nullable = false, precision = 10, scale = 4)
    private BigDecimal costUsd = BigDecimal.ZERO;

    @Builder.Default
    @Column(name = "tool_calls", nullable = false)
    private Integer toolCalls = 0;

    /** The model's closing message. */
    @Column(name = "final_text", columnDefinition = "TEXT")
    private String finalText;

    @Column(name = "error", columnDefinition = "TEXT")
    private String error;
}
