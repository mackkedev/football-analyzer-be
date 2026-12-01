package com.footballanalyzer.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** The agent's post-mortem of a settled round. The lessons are read before the next analysis. */
@Entity
@Table(name = "agent_lesson")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class AgentLesson {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "draw_id", nullable = false, unique = true)
    private Long drawId;

    @Column(name = "proposal_id")
    private Long proposalId;

    @Column(name = "run_id")
    private Long runId;

    @Column(name = "model", length = 80)
    private String model;

    @Column(name = "summary", columnDefinition = "TEXT")
    private String summary;

    /** JSON list: where Svenska folket was wrong. */
    @Column(name = "public_mistakes", columnDefinition = "TEXT")
    private String publicMistakes;

    /** JSON list: where the agent was wrong. */
    @Column(name = "own_mistakes", columnDefinition = "TEXT")
    private String ownMistakes;

    /** JSON list: rules to keep in mind next round. */
    @Column(name = "lessons", columnDefinition = "TEXT")
    private String lessons;

    /** JSON: the numbers behind the post-mortem, computed in code. */
    @Column(name = "facts", columnDefinition = "TEXT")
    private String facts;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
