package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A system (signs per match) built by the optimizer in one run. FULL = Friday, CHECK = Saturday. */
@Entity
@Table(name = "system_proposal")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class SystemProposal {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private Long runId;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    /** FULL | CHECK */
    @Column(name = "kind", nullable = false, length = 10)
    private String kind;

    @Column(name = "rows_count", nullable = false)
    private Integer rowsCount;

    @Column(name = "cost_sek", nullable = false)
    private Integer costSek;

    @Column(name = "budget_sek", nullable = false)
    private Integer budgetSek;

    @Column(name = "p13", nullable = false, precision = 12, scale = 10)
    private BigDecimal p13;

    @Column(name = "value_index", nullable = false, precision = 8, scale = 4)
    private BigDecimal valueIndex;

    @Column(name = "alpha", nullable = false, precision = 5, scale = 3)
    private BigDecimal alpha;

    /** When the streck the system was built on were read. */
    @Column(name = "streck_captured_at")
    private LocalDateTime streckCapturedAt;

    @Column(name = "headline", columnDefinition = "TEXT")
    private String headline;

    @Column(name = "best_value_json", columnDefinition = "TEXT")
    private String bestValueJson;

    @Column(name = "overstreckade_json", columnDefinition = "TEXT")
    private String overstreckadeJson;

    @Column(name = "watchlist_json", columnDefinition = "TEXT")
    private String watchlistJson;

    /** CHECK: what changed since Friday (JSON list), computed in code. */
    @Column(name = "changes_json", columnDefinition = "TEXT")
    private String changesJson;

    /** VALUE (highest p × payout) or SOLO (highest chance of 13 rätt alone). */
    @Column(name = "strategy", length = 10)
    private String strategy;

    /** Every row's estimated 13-rätt payout is at least this. */
    @Column(name = "payout_floor")
    private Long payoutFloor;

    @Column(name = "spikes", length = 40)
    private String spikes;

    @Column(name = "excluded", length = 80)
    private String excluded;

    /** The agent's reasoning for the frame (spikes, excluded signs, floor). */
    @Column(name = "coupon_reason", columnDefinition = "TEXT")
    private String couponReason;

    /** Σ p × estimated payout over the rows: what 13 rätt is worth on average. valueIndex = this / cost. */
    @Column(name = "expected_return", precision = 16, scale = 2)
    private BigDecimal expectedReturn;

    @Column(name = "solo_p13", precision = 12, scale = 10)
    private BigDecimal soloP13;

    @Column(name = "min_payout")
    private Long minPayout;

    @Column(name = "max_payout")
    private Long maxPayout;

    @Column(name = "net_sale_used")
    private Long netSaleUsed;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
