package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A system settled against the official result. */
@Entity
@Table(name = "round_result")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RoundResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "proposal_id", nullable = false, unique = true)
    private Long proposalId;

    /** Correct matches on the best row of the system. */
    @Column(name = "correct", nullable = false)
    private Integer correct;

    @Column(name = "winnings_sek", nullable = false, precision = 14, scale = 2)
    private BigDecimal winningsSek;

    /** JSON: number of rows per correct count, e.g. {"13":0,"12":1,"11":6,"10":20}. */
    @Column(name = "rows_by_correct", columnDefinition = "TEXT")
    private String rowsByCorrect;

    @Column(name = "outcome_row", nullable = false, length = 13)
    private String outcomeRow;

    @Column(name = "settled_at", nullable = false)
    private LocalDateTime settledAt;
}
