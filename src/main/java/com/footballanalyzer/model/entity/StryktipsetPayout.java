package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/**
 * Actual payout for one prize tier of a finalized draw.
 * winDiv 0 = 13 rätt, 1 = 12 rätt, 2 = 11 rätt, 3 = 10 rätt.
 */
@Entity
@Table(name = "stryktipset_payout", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"draw_id", "win_div"})
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class StryktipsetPayout {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "draw_id", nullable = false)
    private StryktipsetDraw draw;

    @Column(name = "win_div", nullable = false)
    private Integer winDiv;

    @Column(name = "name", nullable = false, length = 20)
    private String name;

    @Column(name = "winners", nullable = false)
    private Integer winners;

    /** Payout per winning row in SEK. */
    @Column(name = "amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    /** Number of correct matches this tier pays for (13, 12, 11, 10). */
    public int correctRequired() {
        return 13 - winDiv;
    }
}
