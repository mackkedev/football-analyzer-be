package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Svenska Folket (streck) for one match at one point in time, in percent. One capture = 13 rows, same capturedAt. */
@Entity
@Table(name = "streck_snapshot")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class StreckSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id", nullable = false)
    private Long drawId;

    @Column(name = "event_number", nullable = false)
    private Integer eventNumber;

    @Column(name = "s1", nullable = false, precision = 5, scale = 2)
    private BigDecimal s1;

    @Column(name = "sx", nullable = false, precision = 5, scale = 2)
    private BigDecimal sX;

    @Column(name = "s2", nullable = false, precision = 5, scale = 2)
    private BigDecimal s2;

    /** SVS | MANUAL | MOCK */
    @Column(name = "source", nullable = false, length = 20)
    private String source;

    @Column(name = "captured_at", nullable = false)
    private LocalDateTime capturedAt;

    /** Streck as fractions (0-1) in 1/X/2 order. */
    public double[] fractions() {
        return new double[]{s1.doubleValue() / 100, sX.doubleValue() / 100, s2.doubleValue() / 100};
    }
}
