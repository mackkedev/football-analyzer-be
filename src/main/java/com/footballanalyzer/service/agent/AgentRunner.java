package com.footballanalyzer.service.agent;

import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.model.entity.AgentRun;
import com.footballanalyzer.model.entity.AgentStep;
import com.footballanalyzer.repository.AgentRunRepository;
import com.footballanalyzer.repository.AgentStepRepository;
import com.footballanalyzer.service.agent.AgentTools.ToolExecutor;
import com.footballanalyzer.service.agent.AgentTools.ToolOutcome;
import com.footballanalyzer.service.agent.llm.AgentLlm;
import com.footballanalyzer.service.agent.llm.AgentLlm.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The agent loop: send the task and the tools, run each tool the model asks for, send the results back, and repeat
 * until the model is done. Every model turn and tool call is stored as an agent_step. The run is aborted when it
 * passes the tool-call limit or the cost cap.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentRunner {

    static final int MAX_LOGGED_CHARS = 4000;
    /** Safety net for a model that never stops calling tools without hitting the tool limit (e.g. empty turns). */
    static final int MAX_TURNS = 60;

    private final AgentProperties props;
    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;

    /** The run was stopped by a limit; its status becomes ABORTED. */
    public static class AgentAborted extends RuntimeException {
        public AgentAborted(String message) {
            super(message);
        }
    }

    /**
     * Runs the loop for an already saved RUNNING run. Returns the model's closing text.
     * Throws {@link AgentAborted} when a limit is hit; other exceptions mean the run failed.
     */
    public String run(AgentRun run, AgentLlm llm, String systemPrompt, String instruction, ToolExecutor tools) {
        List<LlmMessage> conversation = new ArrayList<>();
        conversation.add(new UserText(instruction));
        List<ToolSpec> specs = tools.specs();
        int seq = stepRepository.findByRunIdOrderBySeqAsc(run.getId()).size();

        long webSearches = 0;
        for (int turnNo = 0; turnNo < MAX_TURNS; turnNo++) {
            long started = System.currentTimeMillis();
            boolean searchAllowed = webSearches < props.getWebSearch().getMaxPerRun();
            LlmTurn turn = llm.next(systemPrompt, conversation, specs, searchAllowed);
            long elapsed = System.currentTimeMillis() - started;

            webSearches += turn.webSearches();
            double turnCost = cost(turn.inputTokens(), turn.outputTokens())
                    + turn.webSearches() * props.getWebSearch().getPricePerSearchUsd();
            run.setInputTokens(run.getInputTokens() + turn.inputTokens());
            run.setOutputTokens(run.getOutputTokens() + turn.outputTokens());
            run.setCostUsd(run.getCostUsd().add(usd(turnCost)));
            stepRepository.save(AgentStep.builder()
                    .runId(run.getId()).seq(++seq).stepType("LLM")
                    .outputText(truncate(describe(turn)))
                    .durationMs(elapsed)
                    .inputTokens(turn.inputTokens()).outputTokens(turn.outputTokens()).costUsd(usd(turnCost))
                    .createdAt(LocalDateTime.now()).build());
            runRepository.save(run);
            conversation.add(new AssistantTurn(turn));

            if ("refusal".equalsIgnoreCase(turn.stopReason())) {
                throw new IllegalStateException("Modellen avböjde uppgiften.");
            }
            if (run.getCostUsd().doubleValue() > props.getMaxCostUsd()) {
                throw new AgentAborted(String.format("Kostnadstaket nått: %.3f USD av max %.2f USD.",
                        run.getCostUsd().doubleValue(), props.getMaxCostUsd()));
            }
            if (turn.paused() && !turn.wantsTools()) {
                // A web search paused the turn server-side: the assistant turn is sent back as is to continue it
                continue;
            }
            if (!turn.wantsTools()) {
                return turn.text();
            }

            List<ToolResult> results = new ArrayList<>();
            for (ToolCall call : turn.toolCalls()) {
                if (run.getToolCalls() >= props.getMaxToolCalls()) {
                    runRepository.save(run);
                    throw new AgentAborted("Max " + props.getMaxToolCalls() + " verktygsanrop nått.");
                }
                run.setToolCalls(run.getToolCalls() + 1);
                long t0 = System.currentTimeMillis();
                ToolOutcome outcome = tools.execute(call.name(), call.input());
                stepRepository.save(AgentStep.builder()
                        .runId(run.getId()).seq(++seq).stepType("TOOL").tool(call.name())
                        .inputJson(truncate(call.input() == null ? "{}" : call.input().toString()))
                        .outputText(truncate(outcome.content()))
                        .isError(outcome.isError())
                        .durationMs(System.currentTimeMillis() - t0)
                        .createdAt(LocalDateTime.now()).build());
                results.add(new ToolResult(call.id(), outcome.content(), outcome.isError()));
            }
            runRepository.save(run);
            conversation.add(new ToolResults(results));
        }
        throw new AgentAborted("Max " + MAX_TURNS + " modellsvar nått utan att agenten blev klar.");
    }

    double cost(long inputTokens, long outputTokens) {
        return inputTokens * props.getPriceInputPerMtok() / 1_000_000.0
                + outputTokens * props.getPriceOutputPerMtok() / 1_000_000.0;
    }

    private static BigDecimal usd(double v) {
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP);
    }

    private static String describe(LlmTurn turn) {
        String text = turn.text() == null ? "" : turn.text().trim();
        StringBuilder out = new StringBuilder(text);
        if (turn.webSearches() > 0 || !turn.sources().isEmpty()) {
            if (!out.isEmpty()) out.append('\n');
            out.append("Webbsökningar: ").append(turn.webSearches());
            turn.sources().stream().limit(10).forEach(s -> out.append("\n  · ").append(s));
        }
        if (turn.paused()) out.append(out.isEmpty() ? "" : "\n").append("(sökningen pausades – fortsätter)");
        if (turn.wantsTools()) {
            String calls = turn.toolCalls().stream().map(ToolCall::name)
                    .collect(Collectors.groupingBy(n -> n, java.util.LinkedHashMap::new, Collectors.counting()))
                    .entrySet().stream()
                    .map(e -> e.getValue() > 1 ? e.getKey() + " ×" + e.getValue() : e.getKey())
                    .collect(Collectors.joining(", "));
            out.append(out.isEmpty() ? "" : "\n").append("→ ").append(calls);
        }
        return out.isEmpty() ? "(klar)" : out.toString();
    }

    static String truncate(String s) {
        if (s == null) return null;
        return s.length() <= MAX_LOGGED_CHARS ? s : s.substring(0, MAX_LOGGED_CHARS) + " …[trunkerad]";
    }
}
