package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Bookmaker odds for a league match (from The Odds API): the median decimal price across bookmakers per outcome.
 * A market the bookmakers don't offer stays null.
 */
@Entity
@Table(name = "match_odds")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class MatchOdds {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "match_id", nullable = false, unique = true)
    private Match match;

    /** The Odds API event id, used to fetch per-event markets (BTTS). */
    @Column(name = "provider_event_id", length = 64)
    private String providerEventId;

    @Column(name = "home_win", precision = 7, scale = 3)
    private BigDecimal homeWin;

    @Column(precision = 7, scale = 3)
    private BigDecimal draw;

    @Column(name = "away_win", precision = 7, scale = 3)
    private BigDecimal awayWin;

    @Column(name = "over_25", precision = 7, scale = 3)
    private BigDecimal over25;

    @Column(name = "under_25", precision = 7, scale = 3)
    private BigDecimal under25;

    @Column(name = "btts_yes", precision = 7, scale = 3)
    private BigDecimal bttsYes;

    @Column(name = "btts_no", precision = 7, scale = 3)
    private BigDecimal bttsNo;

    /** Number of bookmakers behind the 1X2 median. */
    @Column(name = "bookmakers")
    private Integer bookmakers;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
