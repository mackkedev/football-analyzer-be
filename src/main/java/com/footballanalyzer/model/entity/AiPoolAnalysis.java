package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One AI run on a pool draw (predictions, coupon or probabilities), kept as written — later runs don't overwrite
 * it. Evaluated against the result once the draw is played, and fed back into later analyses.
 */
@Entity
@Table(name = "ai_pool_analysis")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AiPoolAnalysis {

    public static final String PREDICTIONS = "PREDICTIONS";
    public static final String COUPON = "COUPON";
    public static final String PROBABILITIES = "PROBABILITIES";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "draw_id", nullable = false)
    private StryktipsetDraw draw;

    @Column(nullable = false, length = 20)
    private String kind;

    @Column(length = 80)
    private String model;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(columnDefinition = "TEXT")
    private String summary;

    /** JSON list of {@link com.footballanalyzer.service.pool.PoolAnalysisMemory.Pick}. */
    @Column(nullable = false, columnDefinition = "TEXT")
    private String picks;

    @Column(name = "evaluated_at")
    private LocalDateTime evaluatedAt;

    private Integer hits;

    private Integer total;

    @Column(name = "ai_avg_prob", precision = 6, scale = 4)
    private BigDecimal aiAvgProb;

    @Column(name = "odds_avg_prob", precision = 6, scale = 4)
    private BigDecimal oddsAvgProb;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
