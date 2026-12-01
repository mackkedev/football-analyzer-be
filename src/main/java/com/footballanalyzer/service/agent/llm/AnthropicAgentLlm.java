package com.footballanalyzer.service.agent.llm;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageContentParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.ServerToolUsage;
import com.anthropic.models.messages.WebSearchTool20250305;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.config.AgentProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** The agent's model via Anthropic's official Java SDK with tool use. */
public class AnthropicAgentLlm implements AgentLlm {

    private final AgentProperties props;
    private final ObjectMapper objectMapper;
    private final AnthropicClient client;

    public AnthropicAgentLlm(AgentProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.client = AnthropicOkHttpClient.builder()
                .apiKey(props.getApiKey())
                .maxRetries(2)
                .timeout(Duration.ofMinutes(5))
                .build();
    }

    @Override
    public String model() {
        return props.getModel();
    }

    @Override
    public LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools) {
        return next(systemPrompt, conversation, tools, true);
    }

    @Override
    public LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools,
                        boolean webSearchAllowed) {
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(props.getModel())
                .maxTokens(props.getMaxTokens())
                .system(systemPrompt)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(props.getEffort())).build())
                .messages(toParams(conversation));
        for (ToolSpec spec : tools) {
            Tool.InputSchema.Properties.Builder properties = Tool.InputSchema.Properties.builder();
            spec.properties().forEach((k, v) -> properties.putAdditionalProperty(k, JsonValue.from(v)));
            params.addTool(Tool.builder()
                    .name(spec.name())
                    .description(spec.description())
                    .inputSchema(Tool.InputSchema.builder().properties(properties.build()).required(spec.required()).build())
                    .build());
        }
        // Web search (server-side) only next to the agent's own tools, not for the tool-less post-mortem.
        // The basic 20250305 version on purpose: 20260209 filters results with code execution, and with it the
        // agent took its own tools for Python functions ("Verktygen finns inte i Python") and never searched.
        if (webSearch() && webSearchAllowed && !tools.isEmpty()) {
            params.addTool(WebSearchTool20250305.builder().maxUses(props.getWebSearch().getMaxUsesPerTurn()).build());
        }

        Message message = client.messages().create(params.build());

        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        for (ContentBlock block : message.content()) {
            block.text().ifPresent(t -> text.append(t.text()));
            block.toolUse().ifPresent(tu -> calls.add(new ToolCall(tu.id(), tu.name(),
                    objectMapper.valueToTree(tu._input().convert(Object.class)))));
            block.webSearchToolResult().ifPresent(r -> {
                // Search errors come back as a result block (HTTP 200), not as an exception
                r.content().error().ifPresent(err -> sources.add("sökfel: " + err.errorCode()));
                r.content().resultBlocks().ifPresent(results ->
                        results.forEach(s -> sources.add(s.title() + " — " + s.url())));
            });
        }
        var u = message.usage();
        long input = u.inputTokens() + u.cacheCreationInputTokens().orElse(0L) + u.cacheReadInputTokens().orElse(0L);
        long searches = u.serverToolUse().map(ServerToolUsage::webSearchRequests).orElse(0L);
        String stop = message.stopReason().map(Object::toString).orElse(null);
        return new LlmTurn(text.toString(), calls, stop, input, u.outputTokens(), message, searches,
                sources.stream().distinct().toList());
    }

    @Override
    public boolean webSearch() {
        return props.getWebSearch().isEnabled();
    }

    private List<MessageParam> toParams(List<LlmMessage> conversation) {
        List<MessageParam> out = new ArrayList<>();
        for (LlmMessage m : conversation) {
            // instanceof instead of a pattern switch, so it also compiles at language level 17-20 (IntelliJ)
            if (m instanceof UserText u) {
                out.add(MessageParam.ofUser(u.text()));
            } else if (m instanceof AssistantTurn a) {
                out.add(((Message) a.turn().raw()).toParam());
            } else if (m instanceof ToolResults r) {
                List<ContentBlockParam> blocks = new ArrayList<>();
                for (ToolResult res : r.results()) {
                    blocks.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(res.toolCallId())
                            .content(res.content())
                            .isError(res.isError())
                            .build()));
                }
                out.add(MessageParam.ofUser(MessageContentParam.ofContentBlockParams(blocks)));
            }
        }
        return out;
    }
}
