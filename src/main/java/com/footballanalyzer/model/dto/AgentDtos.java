package com.footballanalyzer.model.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;

/** Responses for the Stryktipset agent page. Probabilities and streck are fractions (0-1) in 1/X/2 order. */
public final class AgentDtos {

    private AgentDtos() {}

    public record RoundView(Long id, String product, Integer drawNumber, String drawState, LocalDateTime spelstopp,
                            int budgetSek, boolean simulated, RunSummary latestRun, ProposalView system,
                            ProposalView check, LocalDateTime streckCapturedAt, String streckSource,
                            List<MatchView> matches, LessonView lesson, List<PlayedView> played,
                            String productKey, NextRuns nextRuns, LocalDateTime openMidweekSpelstopp) {}

    /** When the product's scheduled analysis, check and settlement run next (Europe/Stockholm). */
    public record NextRuns(LocalDateTime full, LocalDateTime check, LocalDateTime settle) {}

    public record RunSummary(Long id, String kind, String trigger, String status, String model,
                             LocalDateTime startedAt, LocalDateTime finishedAt, int toolCalls, long inputTokens,
                             long outputTokens, double costUsd, String error, String finalText) {}

    public record ProposalView(Long id, Long runId, String kind, int rows, int costSek, int budgetSek, double p13,
                               double valueIndex, double alpha, LocalDateTime streckCapturedAt, String headline,
                               JsonNode bestValue, JsonNode overstreckade, JsonNode watchlist, JsonNode changes,
                               List<String> signs, LocalDateTime createdAt, ResultView result,
                               String strategy, Long payoutFloor, String spikes, String excluded, String couponReason,
                               Double expectedReturn, Double soloP13, Long minPayout, Long maxPayout, Long netSaleUsed,
                               List<RowView> topRows) {}

    public record RowView(int seq, String signs, double probability, long estPayout, double aloneChance) {}

    public record LessonView(Long drawId, Integer drawNumber, String model, String summary, JsonNode publicMistakes,
                             JsonNode ownMistakes, JsonNode lessons, LocalDateTime createdAt) {}

    public record PlayedView(Long id, String fileName, int rows, LocalDateTime uploadedAt, Integer correct,
                             Double winningsSek, JsonNode rowsByCorrect) {}

    public record ResultView(int correct, double winningsSek, JsonNode rowsByCorrect, String outcomeRow,
                             LocalDateTime settledAt) {}

    public record MatchView(int matchNo, String home, String away, String league, LocalDateTime kickoff,
                            double[] streck, double[] fridayStreck, double[] market, double[] odds, double[] agent,
                            String signs, String pickType, int[] rowsPerSign, String checkSigns, String adjustmentReason, String summary,
                            boolean uncertain, JsonNode news, String outcome, Integer homeGoals, Integer awayGoals) {}

    public record RoundSummary(Long id, Integer drawNumber, LocalDateTime spelstopp, String drawState,
                               String latestRunStatus, Integer rows, Integer costSek, Double p13, Integer correct,
                               Double winningsSek, Integer playedRows, Integer playedCorrect, Double playedWinningsSek) {}

    public record RunView(RunSummary run, Long roundId, Integer drawNumber, List<StepView> steps) {}

    public record StepView(int seq, String type, String tool, String input, String output, boolean error,
                           long durationMs, long inputTokens, long outputTokens, double costUsd,
                           LocalDateTime createdAt) {}

    public record RunStarted(Long runId, Long roundId, String kind, String status) {}

    /**
     * The agent's coupon as inputs for "Kupong & rader": per match number the probability in percent (1/X/2),
     * the spiked sign and the excluded signs, plus rows, payout floor and mode (likely | solo | value).
     */
    public record AgentFrame(Long roundId, Integer drawNumber, String kind, LocalDateTime createdAt,
                             LocalDateTime streckCapturedAt, int rows, long payoutFloor, String mode,
                             java.util.Map<Integer, double[]> probabilities, java.util.Map<Integer, String> spikes,
                             java.util.Map<Integer, List<String>> excluded, String reason, boolean simulated) {}

    public record StreckInput(int matchNo, double s1, double sX, double s2) {}
}
