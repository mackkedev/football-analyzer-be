package com.footballanalyzer.service.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * The language model behind the Stryktipset agent, reduced to what the agent loop needs:
 * send the conversation and the tools, get back text and/or tool calls. Implementations: Anthropic (real),
 * a scripted simulation (no API key, mock profile) and fakes in tests.
 */
public interface AgentLlm {

    LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools);

    /** Same as {@link #next(String, List, List)}, with web search offered only when {@code webSearchAllowed}. */
    default LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools,
                         boolean webSearchAllowed) {
        return next(systemPrompt, conversation, tools);
    }

    /** Model name stored on the run. */
    String model();

    /** A tool the model may call. inputSchema is a JSON Schema object ("properties" and "required"). */
    record ToolSpec(String name, String description, Map<String, Object> properties, List<String> required) {}

    record ToolCall(String id, String name, JsonNode input) {}

    /**
     * One model answer. {@code raw} is the provider's own message (e.g. Anthropic's, with thinking blocks)
     * so it can be sent back unchanged.
     */
    record LlmTurn(String text, List<ToolCall> toolCalls, String stopReason, long inputTokens, long outputTokens,
                   Object raw, long webSearches, List<String> sources) {

        public static final String PAUSE_TURN = "pause_turn";

        public LlmTurn(String text, List<ToolCall> toolCalls, String stopReason, long inputTokens, long outputTokens,
                       Object raw) {
            this(text, toolCalls, stopReason, inputTokens, outputTokens, raw, 0, List.of());
        }

        public boolean wantsTools() {
            return toolCalls != null && !toolCalls.isEmpty();
        }

        /** A server-side tool (web search) paused the turn: send it back unchanged so the model continues. */
        public boolean paused() {
            return PAUSE_TURN.equalsIgnoreCase(stopReason);
        }
    }

    /** Whether this model can search the web itself (server-side tool). */
    default boolean webSearch() {
        return false;
    }

    sealed interface LlmMessage permits UserText, AssistantTurn, ToolResults {}

    record UserText(String text) implements LlmMessage {}

    record AssistantTurn(LlmTurn turn) implements LlmMessage {}

    record ToolResults(List<ToolResult> results) implements LlmMessage {}

    record ToolResult(String toolCallId, String content, boolean isError) {}
}
