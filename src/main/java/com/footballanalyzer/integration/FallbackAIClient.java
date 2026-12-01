package com.footballanalyzer.integration;

import com.footballanalyzer.integration.claude.AIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient.*;
import com.footballanalyzer.integration.gemini.GeminiAIClient;
import com.footballanalyzer.integration.gemini.GeminiApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * The AIClient every service gets: Gemini first, Claude when Gemini fails — an API error (quota, unknown model,
 * bad key), a missing Gemini key, or an empty/unparseable answer. Without CLAUDE_API_KEY it behaves exactly like
 * Gemini alone.
 */
@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class FallbackAIClient implements AIClient {

    private final GeminiAIClient gemini;
    private final ClaudeAIClient claude;

    @Override
    public AnalysisResponse analyzeMatch(String matchContext) {
        return call("match-analysis", () -> gemini.analyzeMatch(matchContext), () -> claude.analyzeMatch(matchContext));
    }

    @Override
    public StryktipsetPredictionsResponse analyzeStryktipset(String matchContext) {
        return call("stryktipset-analysis", () -> gemini.analyzeStryktipset(matchContext),
                () -> claude.analyzeStryktipset(matchContext));
    }

    @Override
    public StryktipsetCouponResponse generateStryktipsetCoupon(String matchContext) {
        return call("stryktipset-coupon", () -> gemini.generateStryktipsetCoupon(matchContext),
                () -> claude.generateStryktipsetCoupon(matchContext));
    }

    @Override
    public BetBuilderResponse analyzeBetBuilder(String matchContext) {
        return call("bet-builder", () -> gemini.analyzeBetBuilder(matchContext),
                () -> claude.analyzeBetBuilder(matchContext));
    }

    @Override
    public StryktipsetProbabilitiesResponse estimateStryktipsetProbabilities(String matchContext) {
        return call("pool-probabilities", () -> gemini.estimateStryktipsetProbabilities(matchContext),
                () -> claude.estimateStryktipsetProbabilities(matchContext));
    }

    @Override
    public RowReviewResponse reviewRowSelection(String selectionContext) {
        return call("row-review", () -> gemini.reviewRowSelection(selectionContext),
                () -> claude.reviewRowSelection(selectionContext));
    }

    @Override
    public PoolLessonsResponse reviewPoolOutcome(String outcomeContext) {
        return call("pool-lessons", () -> gemini.reviewPoolOutcome(outcomeContext),
                () -> claude.reviewPoolOutcome(outcomeContext));
    }

    /** Which model answered the last call on this thread, e.g. "gemini-3.8-flash" (null if none succeeded). */
    public static String lastModel() {
        return LAST_MODEL.get();
    }

    private static final ThreadLocal<String> LAST_MODEL = new ThreadLocal<>();

    private <T> T call(String operation, Supplier<T> primary, Supplier<T> fallback) {
        LAST_MODEL.remove();
        RuntimeException geminiError = null;
        try {
            T result = primary.get();
            if (result != null) {
                LAST_MODEL.set(gemini.getModel());
                return result;
            }
        } catch (RuntimeException e) {
            geminiError = e;
        }
        String why = geminiError != null ? geminiError.getMessage() : "tomt eller ogiltigt svar";

        if (!claude.isConfigured()) {
            log.warn("Gemini failed for {} ({}); no CLAUDE_API_KEY set, so no fallback", operation, why);
            if (geminiError != null) throw geminiError;
            return null;
        }

        log.warn("Gemini failed for {} ({}) — falling back to Claude ({})", operation, why, claude.getModel());
        try {
            T result = fallback.get();
            log.info("Claude fallback answered {}", operation);
            LAST_MODEL.set(claude.getModel());
            return result;
        } catch (RuntimeException e) {
            log.error("Claude fallback also failed for {}: {}", operation, e.getMessage(), e);
            String message = "Både Gemini och Claude misslyckades. Gemini: " + why + " Claude: " + e.getMessage();
            // Keep Gemini's HTTP status (e.g. 429) so the frontend shows the same kind of error as before
            if (geminiError instanceof GeminiApiException g) throw new GeminiApiException(g.getStatus(), message);
            throw new IllegalStateException(message, e);
        }
    }
}
