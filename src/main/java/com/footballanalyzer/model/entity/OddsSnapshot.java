package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 1X2 odds for one match with the margin-free market probability (0-1). */
@Entity
@Table(name = "odds_snapshot")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class OddsSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    @Column(name = "event_number", nullable = false)
    private Integer eventNumber;

    @Column(name = "odds1", nullable = false, precision = 7, scale = 2)
    private BigDecimal odds1;

    @Column(name = "oddsx", nullable = false, precision = 7, scale = 2)
    private BigDecimal oddsX;

    @Column(name = "odds2", nullable = false, precision = 7, scale = 2)
    private BigDecimal odds2;

    @Column(name = "p1", nullable = false, precision = 6, scale = 4)
    private BigDecimal p1;

    @Column(name = "px", nullable = false, precision = 6, scale = 4)
    private BigDecimal pX;

    @Column(name = "p2", nullable = false, precision = 6, scale = 4)
    private BigDecimal p2;

    @Column(name = "source", nullable = false, length = 40)
    private String source;

    @Column(name = "captured_at", nullable = false)
    private LocalDateTime capturedAt;

    public double[] probabilities() {
        return new double[]{p1.doubleValue(), pX.doubleValue(), p2.doubleValue()};
    }
}
