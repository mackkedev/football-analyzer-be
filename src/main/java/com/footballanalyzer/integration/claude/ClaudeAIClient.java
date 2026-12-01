package com.footballanalyzer.integration.claude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.ServerToolUsage;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.WebSearchTool20260209;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.config.ClaudeAIConfig;
import com.footballanalyzer.integration.AiPrompts;
import com.footballanalyzer.integration.AiUsageTracker;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Claude via the official Anthropic Java SDK. Used as the fallback when Gemini fails (see FallbackAIClient),
 * with the same prompts as Gemini so the answers have the same shape.
 */
@Slf4j
@Component
public class ClaudeAIClient implements AIClient {

    /** A web-search turn can pause server-side; resume it at most this many times. */
    private static final int MAX_CONTINUATIONS = 5;
    /** Searches allowed per probability request (13 matches). Each search is billed on top of tokens. */
    private static final long MAX_WEB_SEARCHES = 15;
    /** Server-side refusal fallback: if Claude declines, the API retries on a suitable model itself. */
    private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

    private final ClaudeAIConfig config;
    private final ObjectMapper objectMapper;
    private final AiUsageTracker usageTracker;
    private volatile AnthropicClient client; // built on first use, only when the key is set

    public ClaudeAIClient(ClaudeAIConfig config, ObjectMapper objectMapper, AiUsageTracker usageTracker) {
        this.config = config;
        this.objectMapper = objectMapper;
        this.usageTracker = usageTracker;
    }

    /**
     * True when CLAUDE_API_KEY is set. When it isn't, Spring leaves the literal placeholder
     * in the config, so treat that as missing too.
     */
    public boolean isConfigured() {
        String key = config.getApiKey();
        return key != null && !key.isBlank() && !key.startsWith("${");
    }

    public String getModel() {
        return config.getModel();
    }

    @Override
    public AnalysisResponse analyzeMatch(String matchContext) {
        Answer answer = ask("match-analysis", AiPrompts.MATCH_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.MATCH_RESPONSE_FORMAT, false);
        AnalysisResponse response = parse(answer.text(), AnalysisResponse.class, "match-analysis");
        response.setRawResponse(answer.text());
        response.setModel(config.getModel());
        return response;
    }

    @Override
    public StryktipsetPredictionsResponse analyzeStryktipset(String matchContext) {
        Answer answer = ask("stryktipset-analysis", AiPrompts.STRYKTIPSET_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.STRYKTIPSET_RESPONSE_FORMAT, false);
        return parse(answer.text(), StryktipsetPredictionsResponse.class, "stryktipset-analysis");
    }

    @Override
    public StryktipsetCouponResponse generateStryktipsetCoupon(String matchContext) {
        Answer answer = ask("stryktipset-coupon", AiPrompts.COUPON_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.COUPON_RESPONSE_FORMAT, false);
        return parse(answer.text(), StryktipsetCouponResponse.class, "stryktipset-coupon");
    }

    @Override
    public BetBuilderResponse analyzeBetBuilder(String matchContext) {
        Answer answer = ask("bet-builder", AiPrompts.BET_BUILDER_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.BET_BUILDER_RESPONSE_FORMAT, false);
        BetBuilderResponse response = parse(answer.text(), BetBuilderResponse.class, "bet-builder");
        response.setModel(config.getModel());
        return response;
    }

    /** Like Gemini's grounded call: Claude researches injuries, suspensions and form with web search. */
    @Override
    public StryktipsetProbabilitiesResponse estimateStryktipsetProbabilities(String matchContext) {
        Answer answer = ask("pool-probabilities", AiPrompts.PROBABILITY_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.PROBABILITY_RESPONSE_FORMAT, true);
        StryktipsetProbabilitiesResponse response =
                parse(answer.text(), StryktipsetProbabilitiesResponse.class, "pool-probabilities");
        response.setSources(answer.sources());
        response.setSearches((int) answer.searches());
        return response;
    }

    @Override
    public PoolLessonsResponse reviewPoolOutcome(String outcomeContext) {
        Answer answer = ask("pool-lessons", AiPrompts.LESSONS_SYSTEM_PROMPT,
                outcomeContext + "\n\n" + AiPrompts.LESSONS_RESPONSE_FORMAT, false);
        return parse(answer.text(), PoolLessonsResponse.class, "pool-lessons");
    }

    @Override
    public RowReviewResponse reviewRowSelection(String selectionContext) {
        Answer answer = ask("row-review", AiPrompts.ROW_REVIEW_SYSTEM_PROMPT,
                selectionContext + "\n\n" + AiPrompts.ROW_REVIEW_RESPONSE_FORMAT, false);
        return parse(answer.text(), RowReviewResponse.class, "row-review");
    }

    // ==========================================
    // Claude API call
    // ==========================================

    private record Answer(String text, List<String> sources, long searches) {}

    /**
     * One request (plus resumptions when a web-search turn pauses). Throws on API errors, refusals and empty
     * answers, so the fallback wrapper can report what went wrong.
     */
    private Answer ask(String operation, String system, String user, boolean webSearch) {
        log.info("Sending {} request to Claude (model={}, webSearch={})", operation, config.getModel(), webSearch);
        List<MessageParam> messages = new ArrayList<>();
        messages.add(MessageParam.ofUser(user));
        List<String> sources = new ArrayList<>();
        long searches = 0;
        List<String> searchErrors = new ArrayList<>();

        for (int turn = 0; ; turn++) {
            MessageCreateParams.Builder params = MessageCreateParams.builder()
                    .model(config.getModel())
                    .maxTokens(config.getMaxTokens())
                    .system(system)
                    .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(config.getEffort())).build())
                    .putAdditionalHeader("anthropic-beta", FALLBACK_BETA)
                    .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
                    .messages(messages);
            if (webSearch) {
                params.addTool(WebSearchTool20260209.builder().maxUses(MAX_WEB_SEARCHES).build());
            }

            Message message = client().messages().create(params.build());
            logUsage(operation, message);
            searches += message.usage().serverToolUse().map(ServerToolUsage::webSearchRequests).orElse(0L);

            StringBuilder text = new StringBuilder();
            for (ContentBlock block : message.content()) {
                block.text().ifPresent(t -> text.append(t.text()));
                block.webSearchToolResult().ifPresent(r -> {
                    // Search errors come back as a result block (HTTP 200), not as an exception
                    r.content().error().ifPresent(err -> searchErrors.add(err.errorCode().toString()));
                    r.content().resultBlocks().ifPresent(results ->
                            results.forEach(s -> sources.add(s.title() + " — " + s.url())));
                });
            }

            StopReason stop = message.stopReason().orElse(null);
            if (StopReason.PAUSE_TURN.equals(stop) && turn < MAX_CONTINUATIONS) {
                // Server-side search loop paused: send the turn back unchanged so Claude continues it
                messages.add(message.toParam());
                continue;
            }
            if (StopReason.REFUSAL.equals(stop)) {
                throw new IllegalStateException("Claude avböjde förfrågan (" + operation + ").");
            }
            if (StopReason.MAX_TOKENS.equals(stop)) {
                log.warn("Claude {} answer hit max_tokens ({}) — JSON may be cut off", operation, config.getMaxTokens());
            }
            if (text.isEmpty()) {
                throw new IllegalStateException("Claude gav inget textsvar (" + operation + ", stop_reason=" + stop + ").");
            }
            if (webSearch) {
                List<String> distinct = sources.stream().distinct().toList();
                log.info("Claude {} web search: {} searches, {} sources, errors={}, stop_reason={}",
                        operation, searches, distinct.size(), searchErrors, stop);
                if (searches == 0) {
                    log.warn("Claude did not run any web search for {} — its answer rests on the odds and its "
                            + "training data only", operation);
                }
                if (!searchErrors.isEmpty()) {
                    log.warn("Claude web search returned errors for {}: {} (if 'unavailable' or similar persists, "
                            + "check that web search is enabled for the organisation in the Claude Console)",
                            operation, searchErrors);
                }
            }
            log.debug("Claude {} raw response: {}", operation, text);
            return new Answer(text.toString(), sources.stream().distinct().toList(), searches);
        }
    }

    private AnthropicClient client() {
        if (!isConfigured()) {
            throw new IllegalStateException(
                    "CLAUDE_API_KEY är inte satt. Lägg till den som miljövariabel där backenden körs och starta om.");
        }
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    client = AnthropicOkHttpClient.builder()
                            .apiKey(config.getApiKey())
                            .maxRetries(2) // 408/409/429/5xx and connection errors
                            .timeout(Duration.ofMinutes(10))
                            .build();
                }
            }
        }
        return client;
    }

    private void logUsage(String operation, Message message) {
        var u = message.usage();
        // Cache writes and reads are billed as input too (at different rates; counted at the base rate here)
        long input = u.inputTokens() + u.cacheCreationInputTokens().orElse(0L) + u.cacheReadInputTokens().orElse(0L);
        usageTracker.record("claude", config.getModel(), operation, input, u.outputTokens(),
                config.getPriceInputPerMtok(), config.getPriceOutputPerMtok());
    }

    private <T> T parse(String text, Class<T> type, String operation) {
        try {
            return objectMapper.readValue(extractJson(text), type);
        } catch (Exception e) {
            log.error("Failed to parse Claude {} response. Raw: {}", operation, text, e);
            throw new IllegalStateException("Claude svarade inte med giltig JSON (" + operation + ").", e);
        }
    }

    /** Outermost JSON object in the text — tolerates ```json fences and text around it. */
    private static String extractJson(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return start != -1 && end > start ? text.substring(start, end + 1) : text.trim();
    }

    // ==========================================
    // Structured Analysis Response
    // ==========================================
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class AnalysisResponse {
        @JsonProperty("match_result")
        private PredictionField matchResult;
        private BttsPrediction btts;
        @JsonProperty("more_goals_2nd_half")
        private BooleanPrediction moreGoals2ndHalf;
        @JsonProperty("most_shots_on_goal")
        private TeamPrediction mostShotsOnGoal;
        @JsonProperty("most_yellow_cards")
        private TeamPrediction mostYellowCards;
        @JsonProperty("most_corners")
        private TeamPrediction mostCorners;
        @JsonProperty("data_basis")
        private String dataBasis;

        // Metadata (set after parsing)
        private transient String rawResponse;
        private transient String model;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PredictionField {
        private String prediction; // "1", "X", "2", "1,X", "X,2", "1,2"
        private Double confidence;
        private String reasoning;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BttsPrediction {
        private Boolean prediction;
        private Double confidence;
        private String reasoning;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BooleanPrediction {
        private Boolean prediction;
        private Double confidence;
        private String reasoning;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TeamPrediction {
        private String prediction; // "HOME" or "AWAY"
        private String reasoning;
    }

    // ==========================================
    // Stryktipset DTOs
    // ==========================================
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StryktipsetPredictionsResponse {
        private List<StryktipsetPrediction> predictions;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StryktipsetPrediction {
        @JsonProperty("event_number")
        private Integer eventNumber;
        private String prediction; // "1", "X", "2"
        private Double confidence;
        private String reasoning;
    }

    /** AI review of a computed row selection. */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RowReviewResponse {
        /** "STARK" | "OK" | "SVAG" — overall verdict on the selection. */
        private String verdict;
        /** 2-4 sentence overall conclusion, in Swedish. */
        private String summary;
        private List<RowReviewFinding> findings;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RowReviewFinding {
        /** Match 1-13, or null for a finding about the whole selection. */
        @JsonProperty("event_number")
        private Integer eventNumber;
        /** "HIGH" | "MEDIUM" | "LOW" */
        private String severity;
        private String title;
        private String detail;
        private RowReviewSuggestion suggestion;
    }

    /**
     * Concrete change the user can apply with one click.
     * type: SET_PROBABILITIES (probabilities = 1/X/2 percent), ADD_SPIKE / REMOVE_SPIKE (sign),
     * SET_MIN_PAYOUT / SET_ROWS (value), or NONE.
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RowReviewSuggestion {
        private String type;
        @JsonProperty("event_number")
        private Integer eventNumber;
        private String sign;
        private List<Double> probabilities;
        private Long value;
        /** Short button label, e.g. "Sätt 55/30/15 i match 4". */
        private String label;
    }

    /** The AI's post-mortem of a played pool draw. */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PoolLessonsResponse {
        private String summary;
        @JsonProperty("what_went_well")
        private List<String> whatWentWell;
        @JsonProperty("what_went_wrong")
        private List<String> whatWentWrong;
        /** Reusable rules for later draws. */
        private List<String> lessons;
    }

    /** AI probability estimate for all 13 matches (used to adjust odds-based row probabilities). */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StryktipsetProbabilitiesResponse {
        private List<MatchProbability> matches;
        /** Overall plan for playing the draw to win big (Swedish). */
        @JsonProperty("big_win_plan")
        private String bigWinPlan;
        /** Web searches the model ran (set by the client, not parsed). */
        private transient Integer searches;
        /** Web sources the model used (from Gemini grounding metadata), "title — url". */
        private transient List<String> sources;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MatchProbability {
        @JsonProperty("event_number")
        private Integer eventNumber;
        private Double p1;
        private Double px;
        private Double p2;
        private String reasoning;
        @JsonProperty("key_factors")
        private List<String> keyFactors;
        /** Signs worth playing when aiming for a big win (0-2 of "1", "X", "2"). */
        @JsonProperty("value_signs")
        private List<String> valueSigns;
        /** Why, in one sentence (Swedish). */
        @JsonProperty("value_note")
        private String valueNote;
    }

    // ==========================================
    // Bet Builder DTOs
    // ==========================================
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BetBuilderResponse {
        @JsonProperty("selected_matches")
        private List<BetBuilderMatchPick> selectedMatches;
        @JsonProperty("overall_reasoning")
        private String overallReasoning;
        private transient String model;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BetBuilderMatchPick {
        @JsonProperty("match_id")
        private Long matchId;
        @JsonProperty("bet_options")
        private List<BetBuilderOptionAI> betOptions;
        @JsonProperty("recommended_option")
        private Integer recommendedOption;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BetBuilderOptionAI {
        private String description;
        private List<String> selections;
        @JsonProperty("estimated_odds")
        private Double estimatedOdds;
        private Double confidence;
        private String reasoning;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StryktipsetCouponResponse {
        private List<StryktipsetCouponPick> picks;
        @JsonProperty("total_rows")
        private Integer totalRows;
        private String strategy;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StryktipsetCouponPick {
        @JsonProperty("event_number")
        private Integer eventNumber;
        private List<String> signs; // e.g. ["1"], ["1","X"], ["X","2"], ["1","2"]
        @JsonProperty("value_rating")
        private String valueRating; // "HIGH", "MEDIUM", "LOW"
        private String reasoning;
    }
}
