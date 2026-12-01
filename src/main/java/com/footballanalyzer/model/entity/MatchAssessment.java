package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** The agent's 1X2 probability (0-1) for one match in one run, next to the market's. */
@Entity
@Table(name = "match_assessment")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MatchAssessment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private Long runId;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    @Column(name = "event_number", nullable = false)
    private Integer eventNumber;

    @Column(name = "market_p1", nullable = false, precision = 6, scale = 4)
    private BigDecimal marketP1;

    @Column(name = "market_px", nullable = false, precision = 6, scale = 4)
    private BigDecimal marketPX;

    @Column(name = "market_p2", nullable = false, precision = 6, scale = 4)
    private BigDecimal marketP2;

    @Column(name = "p1", nullable = false, precision = 6, scale = 4)
    private BigDecimal p1;

    @Column(name = "px", nullable = false, precision = 6, scale = 4)
    private BigDecimal pX;

    @Column(name = "p2", nullable = false, precision = 6, scale = 4)
    private BigDecimal p2;

    @Column(name = "adjustment_reason", columnDefinition = "TEXT")
    private String adjustmentReason;

    @Column(name = "summary", columnDefinition = "TEXT")
    private String summary;

    @Builder.Default
    @Column(name = "uncertain", nullable = false)
    private Boolean uncertain = false;

    /** JSON: the team news the agent fetched for the home and away team. */
    @Column(name = "news_json", columnDefinition = "TEXT")
    private String newsJson;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public double[] probabilities() {
        return new double[]{p1.doubleValue(), pX.doubleValue(), p2.doubleValue()};
    }

    public double[] marketProbabilities() {
        return new double[]{marketP1.doubleValue(), marketPX.doubleValue(), marketP2.doubleValue()};
    }
}
