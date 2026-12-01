package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/** One single row of the agent's reduced coupon. */
@Entity
@Table(name = "coupon_row")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class CouponRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "proposal_id", nullable = false)
    private Long proposalId;

    @Column(name = "seq", nullable = false)
    private Integer seq;

    /** One sign per match, e.g. "1X21X1122X121". */
    @Column(name = "signs", nullable = false, length = 13)
    private String signs;

    @Column(name = "probability", nullable = false, precision = 14, scale = 12)
    private BigDecimal probability;

    /** Estimated payout if the row gets 13 rätt. */
    @Column(name = "est_payout", nullable = false)
    private Long estPayout;

    /** Chance that nobody else has the row. */
    @Column(name = "alone_chance", nullable = false, precision = 6, scale = 4)
    private BigDecimal aloneChance;
}
