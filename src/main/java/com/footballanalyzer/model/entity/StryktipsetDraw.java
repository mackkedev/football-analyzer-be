package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "stryktipset_draw")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class StryktipsetDraw {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "product", nullable = false, length = 20)
    private String product; // "stryktipset" or "europatipset"

    @Column(name = "draw_number", nullable = false)
    private Integer drawNumber;

    @Column(name = "draw_state", nullable = false, length = 20)
    private String drawState; // "Open", "Finalized", etc.

    @Column(name = "reg_close_time", nullable = false)
    private LocalDateTime regCloseTime;

    /** Net sale (turnover) in SEK. Grows until close; final value once finalized. Row price is 1 kr. */
    @Column(name = "net_sale", precision = 14, scale = 2)
    private BigDecimal netSale;

    /** Web sources the AI used for its probability estimates, newline separated. */
    @Column(name = "ai_prob_sources", columnDefinition = "TEXT")
    private String aiProbSources;

    @Column(name = "ai_prob_updated_at")
    private LocalDateTime aiProbUpdatedAt;

    /** Which model wrote the probabilities (Gemini, or Claude as fallback). */
    @Column(name = "ai_prob_model", length = 80)
    private String aiProbModel;

    /** Web searches the AI ran for the probabilities. */
    @Column(name = "ai_prob_searches")
    private Integer aiProbSearches;

    /** The AI's overall plan for playing this draw to win big. */
    @Column(name = "ai_big_win_plan", columnDefinition = "TEXT")
    private String aiBigWinPlan;

    /** The AI's own post-mortem once the result is known (JSON, see PoolLearningService). */
    @Column(name = "ai_lessons", columnDefinition = "TEXT")
    private String aiLessons;

    @Column(name = "ai_lessons_at")
    private LocalDateTime aiLessonsAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @OneToMany(mappedBy = "draw", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @OrderBy("eventNumber ASC")
    @Builder.Default
    private List<StryktipsetEvent> events = new ArrayList<>();

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
