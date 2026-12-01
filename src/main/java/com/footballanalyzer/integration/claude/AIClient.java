package com.footballanalyzer.integration.claude;

public interface AIClient {
    ClaudeAIClient.AnalysisResponse analyzeMatch(String matchContext);
    ClaudeAIClient.StryktipsetPredictionsResponse analyzeStryktipset(String matchContext);
    ClaudeAIClient.StryktipsetCouponResponse generateStryktipsetCoupon(String matchContext);
    ClaudeAIClient.BetBuilderResponse analyzeBetBuilder(String matchContext);

    /**
     * Probability estimate (1/X/2) for all 13 matches of a pool draw, researched with web search
     * where the client supports it. Used to adjust odds-based probabilities for row selection.
     */
    ClaudeAIClient.StryktipsetProbabilitiesResponse estimateStryktipsetProbabilities(String matchContext);

    /**
     * Reviews a computed row selection (summary of the rows, per-match coverage, payouts, AI research)
     * and returns conclusions with concrete, user-applicable suggestions. Never changes the rows itself.
     */
    ClaudeAIClient.RowReviewResponse reviewRowSelection(String selectionContext);

    /**
     * Post-mortem of a played pool draw: the AI's own earlier picks next to the results. Returns what went
     * well / wrong and reusable lessons, which are fed into later analyses.
     */
    ClaudeAIClient.PoolLessonsResponse reviewPoolOutcome(String outcomeContext);
}
