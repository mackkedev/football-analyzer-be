package com.footballanalyzer.service.agent.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.config.AgentProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Picks the agent's model: Anthropic when a key is set, otherwise the simulation if allowed (mock profile). */
@Component
@RequiredArgsConstructor
public class AgentLlmFactory {

    private final AgentProperties props;
    private final ObjectMapper objectMapper;
    private volatile AnthropicAgentLlm anthropic;

    public AgentLlm create() {
        if (props.hasApiKey()) {
            if (anthropic == null) {
                synchronized (this) {
                    if (anthropic == null) anthropic = new AnthropicAgentLlm(props, objectMapper);
                }
            }
            return anthropic;
        }
        if (props.isAllowSimulatedLlm()) {
            return new ScriptedAgentLlm(objectMapper);
        }
        throw new IllegalStateException("ANTHROPIC_API_KEY saknas. Sätt den (eller CLAUDE_API_KEY) där backenden körs, "
                + "eller kör med profilen mock för en simulerad agent.");
    }
}
