package com.footballanalyzer.integration.gemini;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.config.GeminiAIConfig;
import com.footballanalyzer.integration.claude.AIClient;
import com.footballanalyzer.integration.AiPrompts;
import com.footballanalyzer.integration.claude.ClaudeAIClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class GeminiAIClient implements AIClient {

    private final WebClient webClient;
    private final GeminiAIConfig config;
    private final ObjectMapper objectMapper;
    private final com.footballanalyzer.integration.AiUsageTracker usageTracker;

    public GeminiAIClient(@Qualifier("geminiWebClient") WebClient webClient,
                          GeminiAIConfig config,
                          ObjectMapper objectMapper,
                          com.footballanalyzer.integration.AiUsageTracker usageTracker) {
        this.webClient = webClient;
        this.config = config;
        this.objectMapper = objectMapper;
        this.usageTracker = usageTracker;
    }

    @Override
    public ClaudeAIClient.AnalysisResponse analyzeMatch(String matchContext) {
        log.info("Sending match analysis request to Gemini (model={})", config.getModel());

        Map<String, Object> requestBody = buildRequest(AiPrompts.MATCH_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.MATCH_RESPONSE_FORMAT);

        try {
            String rawText = callGemini("match-analysis", requestBody);
            if (rawText == null) return null;

            String jsonStr = extractJson(rawText);
            ClaudeAIClient.AnalysisResponse response = objectMapper.readValue(jsonStr, ClaudeAIClient.AnalysisResponse.class);
            response.setRawResponse(rawText);
            response.setModel(config.getModel());
            return response;
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to get match analysis from Gemini", e);
            return null;
        }
    }

    @Override
    public ClaudeAIClient.StryktipsetPredictionsResponse analyzeStryktipset(String matchContext) {
        log.info("Sending Stryktipset analysis request to Gemini (model={})", config.getModel());

        Map<String, Object> requestBody = buildRequest(AiPrompts.STRYKTIPSET_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.STRYKTIPSET_RESPONSE_FORMAT);

        try {
            String rawText = callGemini("stryktipset-analysis", requestBody);
            if (rawText == null) return null;

            String jsonStr = extractJson(rawText);
            return objectMapper.readValue(jsonStr, ClaudeAIClient.StryktipsetPredictionsResponse.class);
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to get Stryktipset analysis from Gemini", e);
            return null;
        }
    }

    @Override
    public ClaudeAIClient.BetBuilderResponse analyzeBetBuilder(String matchContext) {
        log.info("Sending bet builder analysis request to Gemini (model={})", config.getModel());

        Map<String, Object> requestBody = buildRequest(AiPrompts.BET_BUILDER_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.BET_BUILDER_RESPONSE_FORMAT, 6000);

        String rawText = null;
        try {
            rawText = callGemini("bet-builder", requestBody);
            if (rawText == null) return null;

            log.debug("Gemini bet builder raw response: {}", rawText);
            String jsonStr = extractJson(rawText);
            ClaudeAIClient.BetBuilderResponse response = objectMapper.readValue(jsonStr, ClaudeAIClient.BetBuilderResponse.class);
            response.setModel(config.getModel());
            return response;
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to parse bet builder response from Gemini. Raw: {}", rawText, e);
            return null;
        }
    }

    @Override
    public ClaudeAIClient.StryktipsetCouponResponse generateStryktipsetCoupon(String matchContext) {
        log.info("Sending Stryktipset coupon request to Gemini (model={})", config.getModel());

        Map<String, Object> requestBody = buildRequest(AiPrompts.COUPON_SYSTEM_PROMPT,
                matchContext + "\n\n" + AiPrompts.COUPON_RESPONSE_FORMAT, 8192);

        String rawText = null;
        try {
            rawText = callGemini("stryktipset-coupon", requestBody);
            if (rawText == null) return null;

            log.info("Gemini coupon raw response: {}", rawText);
            String jsonStr = extractJson(rawText);
            return objectMapper.readValue(jsonStr, ClaudeAIClient.StryktipsetCouponResponse.class);
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to parse Stryktipset coupon from Gemini. Raw response was: {}", rawText, e);
            return null;
        }
    }

    @Override
    public ClaudeAIClient.PoolLessonsResponse reviewPoolOutcome(String outcomeContext) {
        log.info("Sending pool post-mortem to Gemini (model={})", config.getModel());

        Map<String, Object> requestBody = buildRequest(AiPrompts.LESSONS_SYSTEM_PROMPT,
                outcomeContext + "\n\n" + AiPrompts.LESSONS_RESPONSE_FORMAT, 8192);

        String rawText = null;
        try {
            rawText = callGemini("pool-lessons", requestBody);
            if (rawText == null) return null;
            return objectMapper.readValue(extractJson(rawText), ClaudeAIClient.PoolLessonsResponse.class);
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to parse pool post-mortem from Gemini. Raw response was: {}", rawText, e);
            return null;
        }
    }

    public String getModel() {
        return config.getModel();
    }

    @Override
    public ClaudeAIClient.RowReviewResponse reviewRowSelection(String selectionContext) {
        log.info("Sending row selection review to Gemini (model={})", config.getModel());

        Map<String, Object> requestBody = buildRequest(AiPrompts.ROW_REVIEW_SYSTEM_PROMPT,
                selectionContext + "\n\n" + AiPrompts.ROW_REVIEW_RESPONSE_FORMAT, 8192);

        String rawText = null;
        try {
            rawText = callGemini("row-review", requestBody);
            if (rawText == null) return null;
            return objectMapper.readValue(extractJson(rawText), ClaudeAIClient.RowReviewResponse.class);
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to parse row review from Gemini. Raw response was: {}", rawText, e);
            return null;
        }
    }

    @Override
    public ClaudeAIClient.StryktipsetProbabilitiesResponse estimateStryktipsetProbabilities(String matchContext) {
        log.info("Sending pool probability request to Gemini with Google Search grounding (model={})", config.getModel());

        // Google Search grounding: the model researches injuries, suspensions, form and lineups itself.
        // Structured output (responseMimeType) can't be combined with tools, so JSON is requested in the prompt.
        Map<String, Object> requestBody = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", AiPrompts.PROBABILITY_SYSTEM_PROMPT))),
                "contents", List.of(Map.of("parts", List.of(Map.of("text",
                        matchContext + "\n\n" + AiPrompts.PROBABILITY_RESPONSE_FORMAT)))),
                "tools", List.of(Map.of("google_search", Map.of())),
                "generationConfig", Map.of("temperature", 0.2, "maxOutputTokens", 8192));

        requireApiKey(); // fail with a clear message instead of a generic "no probabilities"
        String rawText = null;
        try {
            GeminiResponse response = postGemini("pool-probabilities", requestBody);
            rawText = allText(response);
            if (rawText == null) return null;

            log.debug("Gemini probability raw response: {}", rawText);
            ClaudeAIClient.StryktipsetProbabilitiesResponse parsed = objectMapper.readValue(
                    extractJson(rawText), ClaudeAIClient.StryktipsetProbabilitiesResponse.class);
            parsed.setSources(groundingSources(response));
            parsed.setSearches(searchCount(response));
            return parsed;
        } catch (Exception e) {
            if (e instanceof GeminiApiException g) throw g; // show the user what to fix
            log.error("Failed to parse pool probabilities from Gemini. Raw: {}", rawText, e);
            return null;
        }
    }

    private String callGemini(String operation, Map<String, Object> requestBody) {
        GeminiResponse response = postGemini(operation, requestBody);

        if (response != null
                && response.getCandidates() != null
                && !response.getCandidates().isEmpty()) {
            GeminiResponse.Candidate candidate = response.getCandidates().get(0);
            if (candidate.getContent() != null
                    && candidate.getContent().getParts() != null
                    && !candidate.getContent().getParts().isEmpty()) {
                String text = candidate.getContent().getParts().get(0).getText();
                log.debug("Gemini raw response: {}", text);
                return text;
            }
        }
        log.error("Empty or unexpected response from Gemini");
        return null;
    }

    private GeminiResponse postGemini(String operation, Map<String, Object> requestBody) {
        // Key goes in the x-goog-api-key header: never part of a URL (logs, URI template expansion)
        GeminiResponse response = webClient.post()
                .uri("/v1beta/models/{model}:generateContent", config.getModel())
                .header("x-goog-api-key", requireApiKey())
                .bodyValue(requestBody)
                .exchangeToMono(clientResponse -> {
                    if (clientResponse.statusCode().isError()) {
                        int status = clientResponse.statusCode().value();
                        return clientResponse.bodyToMono(String.class)
                                .defaultIfEmpty("")
                                .flatMap(body -> {
                                    log.error("Gemini API error ({}): {}", clientResponse.statusCode(), body);
                                    return reactor.core.publisher.Mono.<GeminiResponse>error(
                                            GeminiApiException.from(status, config.getModel(), body));
                                });
                    }
                    return clientResponse.bodyToMono(GeminiResponse.class);
                })
                .block();
        logUsage(operation, response);
        return response;
    }

    private void logUsage(String operation, GeminiResponse response) {
        if (response == null || response.getUsageMetadata() == null) return;
        GeminiResponse.UsageMetadata u = response.getUsageMetadata();
        // Thinking tokens are billed as output; search results fed back to the model count as input
        long input = orZero(u.getPromptTokenCount()) + orZero(u.getToolUsePromptTokenCount());
        long output = orZero(u.getCandidatesTokenCount()) + orZero(u.getThoughtsTokenCount());
        usageTracker.record("gemini", config.getModel(), operation, input, output,
                config.getPriceInputPerMtok(), config.getPriceOutputPerMtok());
    }

    private static long orZero(Long v) {
        return v != null ? v : 0;
    }

    /**
     * The key comes from the GEMINI_API_KEY environment variable. When it isn't set, Spring leaves the
     * literal "${GEMINI_API_KEY}" placeholder in the config, so treat that as missing too.
     */
    private String requireApiKey() {
        String key = config.getApiKey();
        if (key == null || key.isBlank() || key.startsWith("${")) {
            throw new IllegalStateException(
                    "GEMINI_API_KEY är inte satt. Lägg till den som miljövariabel där backenden körs och starta om.");
        }
        return key;
    }

    /** Joins all text parts of the first candidate — grounded answers are often split across parts. */
    private String allText(GeminiResponse response) {
        if (response == null || response.getCandidates() == null || response.getCandidates().isEmpty()) {
            log.error("Empty response from Gemini");
            return null;
        }
        GeminiResponse.Candidate candidate = response.getCandidates().get(0);
        if (candidate.getContent() == null || candidate.getContent().getParts() == null) {
            log.error("Gemini returned no content (finishReason={})", candidate.getFinishReason());
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (GeminiResponse.Part part : candidate.getContent().getParts()) {
            if (part.getText() != null) sb.append(part.getText());
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /** Web sources used by Google Search grounding, as "title — uri". */
    /** Google searches Gemini ran for a grounded answer (its query list). */
    private static Integer searchCount(GeminiResponse response) {
        if (response == null || response.getCandidates() == null || response.getCandidates().isEmpty()) return 0;
        GeminiResponse.GroundingMetadata meta = response.getCandidates().get(0).getGroundingMetadata();
        return meta == null || meta.getWebSearchQueries() == null ? 0 : meta.getWebSearchQueries().size();
    }

    private List<String> groundingSources(GeminiResponse response) {
        if (response == null || response.getCandidates() == null || response.getCandidates().isEmpty()) {
            return List.of();
        }
        GeminiResponse.GroundingMetadata meta = response.getCandidates().get(0).getGroundingMetadata();
        if (meta == null || meta.getGroundingChunks() == null) return List.of();
        return meta.getGroundingChunks().stream()
                .map(GeminiResponse.GroundingChunk::getWeb)
                .filter(java.util.Objects::nonNull)
                .map(w -> (w.getTitle() != null ? w.getTitle() : "source") + " — " + w.getUri())
                .distinct()
                .toList();
    }

    private Map<String, Object> buildRequest(String systemPrompt, String userMessage) {
        return buildRequest(systemPrompt, userMessage, config.getMaxTokens());
    }

    private Map<String, Object> buildRequest(String systemPrompt, String userMessage, int maxTokens) {
        return Map.of(
                "systemInstruction", Map.of(
                        "parts", List.of(Map.of("text", systemPrompt))
                ),
                "contents", List.of(
                        Map.of("parts", List.of(Map.of("text", userMessage)))
                ),
                "generationConfig", Map.of(
                        "temperature", 0.4,
                        "maxOutputTokens", maxTokens
                )
        );
    }

    private String extractJson(String text) {
        String cleaned = text.trim();
        // Strip markdown code blocks
        if (cleaned.startsWith("```json")) {
            cleaned = cleaned.substring(7);
        } else if (cleaned.startsWith("```")) {
            cleaned = cleaned.substring(3);
        }
        if (cleaned.endsWith("```")) {
            cleaned = cleaned.substring(0, cleaned.length() - 3);
        }
        cleaned = cleaned.trim();
        // Find outermost JSON object — handles any stray text before or after the JSON
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start != -1 && end != -1 && end > start) {
            return cleaned.substring(start, end + 1);
        }
        return cleaned;
    }

    // ==========================================
    // Gemini API Response DTOs
    // ==========================================
    @lombok.Data
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public static class GeminiResponse {
        private List<Candidate> candidates;
        private UsageMetadata usageMetadata;

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class UsageMetadata {
            private Long promptTokenCount;
            private Long candidatesTokenCount;
            private Long thoughtsTokenCount;
            private Long toolUsePromptTokenCount;
        }

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class Candidate {
            private Content content;
            private String finishReason;
            private GroundingMetadata groundingMetadata;
        }

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class GroundingMetadata {
            private List<GroundingChunk> groundingChunks;
            private List<String> webSearchQueries;
        }

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class GroundingChunk {
            private WebSource web;
        }

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class WebSource {
            private String uri;
            private String title;
        }

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class Content {
            private List<Part> parts;
        }

        @lombok.Data
        @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
        public static class Part {
            private String text;
        }
    }

}
