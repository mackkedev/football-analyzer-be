package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/** The signs chosen for one match in a system. */
@Entity
@Table(name = "system_pick")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class SystemPick {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "proposal_id", nullable = false)
    private Long proposalId;

    @Column(name = "event_number", nullable = false)
    private Integer eventNumber;

    /** "1", "X", "2", "1X", "12", "X2" or "1X2" */
    @Column(name = "signs", nullable = false, length = 3)
    private String signs;

    /** SPIK | HALV | HEL */
    @Column(name = "pick_type", nullable = false, length = 5)
    private String pickType;

    @Column(name = "covered_p", nullable = false, precision = 6, scale = 4)
    private BigDecimal coveredP;

    @Column(name = "covered_streck", nullable = false, precision = 6, scale = 4)
    private BigDecimal coveredStreck;

    /** Coupon rows with 1 / X / 2 in this match. */
    @Builder.Default
    @Column(name = "rows_1", nullable = false)
    private Integer rows1 = 0;

    @Builder.Default
    @Column(name = "rows_x", nullable = false)
    private Integer rowsX = 0;

    @Builder.Default
    @Column(name = "rows_2", nullable = false)
    private Integer rows2 = 0;
}
