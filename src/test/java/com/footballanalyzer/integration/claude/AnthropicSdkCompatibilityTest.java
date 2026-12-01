package com.footballanalyzer.integration.claude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.WebSearchTool20260209;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Anthropic SDK checks the Jackson version when a client is built; Spring Boot's dependency management
 * can pull Jackson below what the SDK needs. This fails the build instead of the first fallback call.
 */
class AnthropicSdkCompatibilityTest {

    @Test
    void clientAndRequestBuildWithTheProjectsJackson() {
        AnthropicClient client = assertDoesNotThrow(() -> AnthropicOkHttpClient.builder().apiKey("test").build());
        client.close();

        MessageCreateParams params = MessageCreateParams.builder()
                .model("claude-opus-5-5")
                .maxTokens(16000L)
                .system("system")
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of("medium")).build())
                .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
                .messages(List.of(MessageParam.ofUser("hello")))
                .addTool(WebSearchTool20260209.builder().maxUses(15L).build())
                .build();
        assertEquals("claude-opus-5-5", params.model().asString());
    }
}
