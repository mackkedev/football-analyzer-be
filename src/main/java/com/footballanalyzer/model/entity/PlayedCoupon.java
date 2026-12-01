package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Rows the user actually submitted to Svenska Spel for a round (may differ from the agent's coupon). */
@Entity
@Table(name = "played_coupon")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PlayedCoupon {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    @Column(name = "file_name", length = 200)
    private String fileName;

    /** One row per line, e.g. "1X21X1122X121". */
    @Column(name = "rows_text", nullable = false, columnDefinition = "TEXT")
    private String rowsText;

    @Column(name = "rows_count", nullable = false)
    private Integer rowsCount;

    @Column(name = "uploaded_at", nullable = false)
    private LocalDateTime uploadedAt;

    @Column(name = "correct")
    private Integer correct;

    @Column(name = "winnings_sek", precision = 14, scale = 2)
    private BigDecimal winningsSek;

    @Column(name = "rows_by_correct", columnDefinition = "TEXT")
    private String rowsByCorrect;

    @Column(name = "settled_at")
    private LocalDateTime settledAt;

    public java.util.List<String> rows() {
        return rowsText.lines().map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
