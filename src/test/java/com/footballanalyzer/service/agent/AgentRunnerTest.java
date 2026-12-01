package com.footballanalyzer.service.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.agent.AgentProviders.TeamFormInfo;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNews;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNewsProvider;
import com.footballanalyzer.integration.agent.mock.MockRoundData;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.repository.*;
import com.footballanalyzer.service.agent.AgentTools.RunContext;
import com.footballanalyzer.service.agent.llm.AgentLlm;
import com.footballanalyzer.service.agent.llm.ScriptedAgentLlm;
import com.footballanalyzer.service.rowvalue.RowSelectionService;
import com.footballanalyzer.service.rowvalue.RowValueCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/** The agent loop with a fake LLM: tool calls, the ±5 pp rule, the limits, and a full scripted run. */
class AgentRunnerTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private AgentProperties props;
    private AgentRun run;
    private RunContext ctx;
    private AgentTools tools;
    private AgentRunner runner;
    private final List<AgentStep> steps = new ArrayList<>();
    private final Map<String, MatchAssessment> assessments = new TreeMap<>();
    private final List<SystemProposal> proposals = new ArrayList<>();
    private final List<SystemPick> picks = new ArrayList<>();
    private final List<CouponRow> couponRows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        props = new AgentProperties();
        run = AgentRun.builder().id(7L).drawId(1L).kind(AgentRun.Kind.FULL).trigger("MANUAL")
                .status(AgentRun.Status.RUNNING).startedAt(LocalDateTime.now()).build();

        StryktipsetDraw draw = StryktipsetDraw.builder().id(1L).product(MockRoundData.PRODUCT).drawNumber(4981)
                .drawState("Open").regCloseTime(LocalDateTime.of(2026, 11, 28, 15, 59)).build();
        List<StryktipsetEvent> events = new ArrayList<>();
        List<StreckSnapshot> streck = new ArrayList<>();
        List<OddsSnapshot> odds = new ArrayList<>();
        LocalDateTime at = LocalDateTime.of(2026, 11, 27, 21, 0);
        for (int i = 0; i < 13; i++) {
            MockRoundData.Match m = MockRoundData.MATCHES.get(i);
            StryktipsetEvent e = new StryktipsetEvent();
            e.setEventNumber(i + 1);
            e.setHomeTeam(m.home());
            e.setAwayTeam(m.away());
            e.setLeagueName(m.league());
            events.add(e);
            streck.add(StreckSnapshot.builder().drawId(1L).eventNumber(i + 1).s1(bd(m.streckFriday()[0]))
                    .sX(bd(m.streckFriday()[1])).s2(bd(m.streckFriday()[2])).source("MOCK").capturedAt(at).build());
            double[] p = RowValueCalculator.probabilitiesFromOdds(new double[][]{m.odds()})[0];
            odds.add(OddsSnapshot.builder().drawId(1L).eventNumber(i + 1).odds1(bd(m.odds()[0])).oddsX(bd(m.odds()[1]))
                    .odds2(bd(m.odds()[2])).p1(bd(p[0])).pX(bd(p[1])).p2(bd(p[2])).source("MOCK").capturedAt(at).build());
        }
        ctx = new RunContext(run, draw, events, streck, odds, List.of(), List.of(), List.of());

        TeamNewsProvider news = new TeamNewsProvider() {
            public TeamNews news(String team) {
                TeamNews n = MockRoundData.NEWS.get(team);
                return n != null ? n : TeamNews.unknown(team, "saknas");
            }

            public TeamFormInfo form(String team) {
                return TeamFormInfo.unknown(team, "saknas");
            }
        };

        // Turnover and pool share as the row engine would estimate them
        RowSelectionService rowSelection = mock(RowSelectionService.class);
        when(rowSelection.estimatePool(any(), any(), any())).thenReturn(
                new RowSelectionService.PoolEstimate(30_000_000, "test", null, 0.39, List.of()));
        LessonService lessons = mock(LessonService.class);
        when(lessons.memory(any(), any())).thenAnswer(i -> mapper.createObjectNode().put("note", "Inga lärdomar."));
        tools = new AgentTools(props, mapper, news, assessmentRepo(), proposalRepo(), pickRepo(), couponRowRepo(),
                new CouponBuilder(rowSelection, props), lessons);

        AgentRunRepository runRepo = mock(AgentRunRepository.class);
        when(runRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        AgentStepRepository stepRepo = mock(AgentStepRepository.class);
        when(stepRepo.save(any())).thenAnswer(i -> {
            steps.add(i.getArgument(0));
            return i.getArgument(0);
        });
        when(stepRepo.findByRunIdOrderBySeqAsc(anyLong())).thenAnswer(i -> List.copyOf(steps));
        runner = new AgentRunner(props, runRepo, stepRepo);
    }

    // ==========================================

    @Test
    void executesRequestedToolsAndLogsEveryStep() {
        FakeLlm llm = new FakeLlm(
                conv -> turn(call("get_round", obj())),
                conv -> turn(call("get_odds", obj().put("matchNo", 1)), call("get_streck", obj().put("matchNo", 1))),
                conv -> done("Klar."));

        String text = runner.run(run, llm, "system", "uppdrag", tools.forRun(ctx));

        assertEquals("Klar.", text);
        assertEquals(3, run.getToolCalls());
        assertEquals(List.of("LLM", "TOOL", "LLM", "TOOL", "TOOL", "LLM"), steps.stream().map(AgentStep::getStepType).toList());
        assertEquals(List.of("get_round", "get_odds", "get_streck"),
                steps.stream().filter(s -> s.getTool() != null).map(AgentStep::getTool).toList());
        assertTrue(steps.stream().noneMatch(AgentStep::getIsError));
        // get_odds returns the margin-free market probability (percent, sums to 100)
        JsonNode odds = lastResult(llm, "get_odds");
        JsonNode market = odds.path("marketProbability");
        assertEquals(100, market.path("1").asDouble() + market.path("X").asDouble() + market.path("2").asDouble(), 0.2);
        assertTrue(odds.path("marginPercent").asDouble() > 0);
    }

    @Test
    void assessmentOutsidePlusMinusFiveIsRejectedAndTheAgentCorrects() {
        // Match 1 (Arsenal–Brentford): market for "1" is about 66 %
        double m1 = ctx.odds().get(0).getP1().doubleValue() * 100;
        double mx = ctx.odds().get(0).getPX().doubleValue() * 100;
        double tooHigh = m1 + 8;
        FakeLlm llm = new FakeLlm(
                conv -> turn(call("save_assessment", assessment(1, tooHigh, mx - 8, 100 - tooHigh - (mx - 8), "Saka tillbaka"))),
                conv -> {
                    AgentLlm.ToolResult r = lastToolResult(conv);
                    assertTrue(r.isError());
                    assertTrue(r.content().contains("±5"), r.content());
                    return turn(call("save_assessment", assessment(1, m1 + 4, mx - 4, 100 - (m1 + 4) - (mx - 4), "Saka tillbaka")));
                },
                conv -> {
                    assertFalse(lastToolResult(conv).isError());
                    return done("Rättat.");
                });

        runner.run(run, llm, "system", "uppdrag", tools.forRun(ctx));

        MatchAssessment saved = assessments.get("7-1");
        assertNotNull(saved);
        assertEquals((m1 + 4) / 100, saved.getP1().doubleValue(), 0.001);
        assertTrue(steps.stream().anyMatch(AgentStep::getIsError));
    }

    @Test
    void assessmentMustSumTo100AndExplainAdjustments() {
        double m1 = ctx.odds().get(0).getP1().doubleValue() * 100;
        double mx = ctx.odds().get(0).getPX().doubleValue() * 100;
        double m2 = ctx.odds().get(0).getP2().doubleValue() * 100;
        var exec = tools.forRun(ctx);

        var badSum = exec.execute("save_assessment", assessment(1, m1, mx, m2 + 3, ""));
        assertTrue(badSum.isError());
        assertTrue(badSum.content().contains("100"), badSum.content());

        var noReason = exec.execute("save_assessment", assessment(1, m1 + 3, mx - 3, m2, ""));
        assertTrue(noReason.isError());
        assertTrue(noReason.content().contains("adjustmentReason"));

        assertFalse(exec.execute("save_assessment", assessment(1, m1, mx, m2, "")).isError());
    }

    @Test
    void buildCouponNeedsAllAssessmentsAndKeepsFloorAndBudget() {
        var exec = tools.forRun(ctx);
        var early = exec.execute("build_coupon", frame(100_000));
        assertTrue(early.isError());
        assertTrue(early.content().contains("saknas"));

        saveMarketAssessments(exec);
        assertTrue(exec.execute("build_coupon", frame(10_000)).isError(), "floor under the minimum");
        var ok = exec.execute("build_coupon", frame(100_000));
        assertFalse(ok.isError(), ok.content());
        assertEquals(1, proposals.size());
        SystemProposal p = proposals.get(0);
        assertTrue(p.getCostSek() <= 512);
        assertEquals(p.getCostSek(), couponRows.size());
        assertTrue(couponRows.stream().allMatch(r -> r.getEstPayout() >= 100_000));
        assertEquals(13, picks.size());
        assertEquals("VALUE", p.getStrategy());

        // Building again replaces the coupon
        assertFalse(exec.execute("build_coupon", frame(200_000)).isError());
        assertEquals(1, proposals.size());
        assertTrue(couponRows.stream().allMatch(r -> r.getEstPayout() >= 200_000));
    }

    @Test
    void spikeOnOverstreckadSignUnder60PercentIsRejected() {
        var exec = tools.forRun(ctx);
        saveMarketAssessments(exec);
        // Manchester City (match 6): agent lowers "1" to 55 % against 68 % streck → value .81
        OddsSnapshot city = ctx.odds().get(5);
        double mx = city.getPX().doubleValue() * 100;
        assertFalse(exec.execute("save_assessment", assessment(6, 55, mx, 45 - mx, "Rodri borta")).isError());
        ObjectNode f = frame(100_000);
        f.putArray("spikes").addObject().put("matchNo", 6).put("sign", "1");
        var res = exec.execute("build_coupon", f);
        assertTrue(res.isError());
        assertTrue(res.content().contains("inte tillåten"), res.content());

        ObjectNode ok = frame(100_000);
        ok.putArray("spikes").addObject().put("matchNo", 5).put("sign", "1");   // Liverpool 1: 74 %
        ok.putArray("excluded").addObject().put("matchNo", 1).put("signs", "2"); // no Brentford win
        var built = exec.execute("build_coupon", ok);
        assertFalse(built.isError(), built.content());
        assertTrue(couponRows.stream().allMatch(r -> r.getSigns().charAt(4) == '1' && r.getSigns().charAt(0) != '2'));
        assertEquals("5:1", proposals.get(0).getSpikes());
        assertEquals("1:2", proposals.get(0).getExcluded());
    }

    private void saveMarketAssessments(AgentTools.ToolExecutor exec) {
        for (OddsSnapshot o : ctx.odds()) {
            double p1 = o.getP1().doubleValue() * 100, px = o.getPX().doubleValue() * 100;
            assertFalse(exec.execute("save_assessment", assessment(o.getEventNumber(), p1, px, 100 - p1 - px, "")).isError());
        }
    }

    private ObjectNode frame(long floor) {
        ObjectNode f = obj().put("payoutFloor", floor).put("strategy", "VALUE").put("reason", "Test.");
        f.putArray("spikes");
        f.putArray("excluded");
        return f;
    }

    @Test
    void unknownToolAndForeignTeamAreErrors() {
        var exec = tools.forRun(ctx);
        assertTrue(exec.execute("place_bet", obj()).isError());
        assertTrue(exec.execute("get_team_news", obj().put("team", "Real Madrid")).isError());
        assertFalse(exec.execute("get_team_news", obj().put("team", "arsenal")).isError());
    }

    @Test
    void abortsAtMaxToolCalls() {
        props.setMaxToolCalls(5);
        FakeLlm llm = new FakeLlm(conv -> turn(call("get_round", obj()), call("get_round", obj())));

        AgentRunner.AgentAborted e = assertThrows(AgentRunner.AgentAborted.class,
                () -> runner.run(run, llm, "system", "uppdrag", tools.forRun(ctx)));
        assertTrue(e.getMessage().contains("5 verktygsanrop"));
        assertEquals(5, run.getToolCalls());
    }

    @Test
    void abortsAtCostCap() {
        props.setMaxCostUsd(0.5);
        props.setPriceInputPerMtok(2.0);
        // 200k input tokens per turn = 0.40 USD: the second turn passes the cap
        FakeLlm llm = new FakeLlm(conv -> new AgentLlm.LlmTurn("", List.of(call("get_round", obj())), "tool_use", 200_000, 0, null));

        AgentRunner.AgentAborted e = assertThrows(AgentRunner.AgentAborted.class,
                () -> runner.run(run, llm, "system", "uppdrag", tools.forRun(ctx)));
        assertTrue(e.getMessage().contains("Kostnadstaket"));
        assertEquals(2, llm.calls);
        assertEquals(0.8, run.getCostUsd().doubleValue(), 1e-9);
        assertEquals(400_000, run.getInputTokens());
    }

    @Test
    void scriptedAgentRunsTheWholeFlowWithinTheRules() {
        String text = runner.run(run, new ScriptedAgentLlm(mapper), "system", "uppdrag", tools.forRun(ctx));

        assertTrue(text.startsWith("Klart."), text);
        assertTrue(steps.stream().noneMatch(AgentStep::getIsError),
                () -> steps.stream().filter(AgentStep::getIsError).map(AgentStep::getOutputText).toList().toString());
        assertTrue(run.getToolCalls() <= props.getMaxToolCalls());
        assertEquals(13, assessments.size());
        for (MatchAssessment a : assessments.values()) {
            double[] p = a.probabilities(), m = a.marketProbabilities();
            assertEquals(1, p[0] + p[1] + p[2], 0.002);
            for (int i = 0; i < 3; i++) assertTrue(Math.abs(p[i] - m[i]) <= 0.0501, "match " + a.getEventNumber());
        }
        // Coventry–Middlesbrough has no news in the example data: kept at the market and marked uncertain
        MatchAssessment coventry = assessments.get("7-10");
        assertTrue(coventry.getUncertain());
        assertArrayEquals(coventry.marketProbabilities(), coventry.probabilities(), 0.0015);

        SystemProposal proposal = proposals.get(0);
        assertTrue(proposal.getCostSek() <= 512);
        assertEquals(proposal.getCostSek(), couponRows.size());
        assertTrue(couponRows.stream().allMatch(r -> r.getEstPayout() >= proposal.getPayoutFloor()));
        assertNotNull(proposal.getHeadline());
        assertNotNull(proposal.getBestValueJson());
        assertEquals(0, run.getCostUsd().signum());
    }

    // ==========================================
    // Fake LLM and helpers
    // ==========================================

    /** Answers with the scripted turns in order; the last one repeats. */
    static class FakeLlm implements AgentLlm {
        private final List<Function<List<LlmMessage>, LlmTurn>> script;
        final List<List<LlmMessage>> seen = new ArrayList<>();
        int calls;

        @SafeVarargs
        FakeLlm(Function<List<LlmMessage>, LlmTurn>... script) {
            this.script = List.of(script);
        }

        final List<Boolean> webSearchAllowed = new ArrayList<>();

        @Override
        public LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools) {
            seen.add(List.copyOf(conversation));
            return script.get(Math.min(calls++, script.size() - 1)).apply(conversation);
        }

        @Override
        public LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools,
                            boolean webSearchAllowed) {
            this.webSearchAllowed.add(webSearchAllowed);
            return next(systemPrompt, conversation, tools);
        }

        @Override
        public String model() {
            return "fake";
        }
    }

    // ==========================================
    // Web search (fallback for team news)
    // ==========================================

    private static AgentLlm.LlmTurn searched(String stop, long searches, AgentLlm.ToolCall... calls) {
        return new AgentLlm.LlmTurn("", List.of(calls), stop, 100, 20, null, searches,
                List.of("BBC Sport — https://www.bbc.co.uk/sport/football/123"));
    }

    @Test
    void pausedSearchTurnContinuesAndSearchesAreCosted() {
        props.setPriceInputPerMtok(0);
        props.setPriceOutputPerMtok(0);
        FakeLlm llm = new FakeLlm(
                conv -> searched("pause_turn", 3),
                conv -> searched("end_turn", 2),
                conv -> done("ska aldrig nås"));

        String text = runner.run(run, llm, "system", "uppdrag", tools.forRun(ctx));

        assertEquals("", text);
        assertEquals(2, llm.calls, "the paused turn is continued, the finished one ends the run");
        assertEquals(0.05, run.getCostUsd().doubleValue(), 1e-9);
        assertEquals(0, run.getToolCalls(), "web searches don't count as the agent's own tool calls");
        assertTrue(steps.get(0).getOutputText().contains("Webbsökningar: 3"));
        assertTrue(steps.get(0).getOutputText().contains("bbc.co.uk"));
        assertTrue(steps.get(0).getOutputText().contains("pausades"));
    }

    @Test
    void webSearchIsWithdrawnAtTheRunLimit() {
        props.getWebSearch().setMaxPerRun(5);
        FakeLlm llm = new FakeLlm(
                conv -> searched("tool_use", 4, call("get_round", obj())),
                conv -> searched("tool_use", 2, call("get_round", obj())),
                conv -> done("Klar."));

        runner.run(run, llm, "system", "uppdrag", tools.forRun(ctx));

        assertEquals(List.of(true, true, false), llm.webSearchAllowed);
    }

    @Test
    void teamNewsWithoutDataPointsToWebSearch() {
        var exec = tools.forRun(ctx);
        var coventry = exec.execute("get_team_news", obj().put("team", "Coventry")); // no news in the example data
        assertFalse(coventry.isError());
        assertTrue(coventry.content().contains("\"known\":false"));
        assertTrue(coventry.content().contains("hint"));
        var arsenal = exec.execute("get_team_news", obj().put("team", "Arsenal"));
        assertFalse(arsenal.content().contains("hint"));

        props.getWebSearch().setEnabled(false);
        assertFalse(exec.execute("get_team_news", obj().put("team", "Coventry")).content().contains("hint"));
    }

    @Test
    void europatipsetGetsTheSmallerCouponAndItsOwnFloorBounds() {
        StryktipsetDraw europa = StryktipsetDraw.builder().id(1L).product(MockRoundData.EUROPA_PRODUCT).drawNumber(2629)
                .drawState("Open").regCloseTime(LocalDateTime.of(2026, 11, 29, 14, 59)).build();
        RunContext europaCtx = new RunContext(run, europa, ctx.events(), ctx.streck(), ctx.odds(), List.of(), List.of(), List.of());
        AgentTools.ToolExecutor executor = tools.forRun(europaCtx);

        JsonNode round = read(executor.execute("get_round", obj()).content());
        assertEquals("Europatipset", round.path("product").asText());
        assertEquals(192, round.path("couponRows").asInt());
        assertEquals(15_000, round.path("payoutFloorMinKr").asLong());
        assertEquals(300_000, round.path("payoutFloorMaxKr").asLong());
        assertTrue(executor.specs().stream().anyMatch(s -> s.name().equals("build_coupon") && s.description().contains("192 enkelrader")));

        String text = runner.run(run, new ScriptedAgentLlm(mapper), "system", "uppdrag", executor);

        assertTrue(text.startsWith("Klart."), text);
        SystemProposal proposal = proposals.get(0);
        assertEquals(192, (int) proposal.getBudgetSek());
        assertTrue(proposal.getCostSek() <= 192);
        assertEquals(proposal.getCostSek(), couponRows.size());
        assertTrue(proposal.getPayoutFloor() >= 15_000 && proposal.getPayoutFloor() <= 300_000, "" + proposal.getPayoutFloor());
    }

    @Test
    void europatipsetFloorOutsideItsBoundsIsRejected() {
        StryktipsetDraw europa = StryktipsetDraw.builder().id(1L).product("europatipset").drawNumber(2629)
                .drawState("Open").regCloseTime(LocalDateTime.of(2026, 11, 29, 14, 59)).build();
        AgentTools.ToolExecutor executor = tools.forRun(
                new RunContext(run, europa, ctx.events(), ctx.streck(), ctx.odds(), List.of(), List.of(), List.of()));
        AgentTools.ToolOutcome out = executor.execute("build_coupon", obj().put("payoutFloor", 500_000).put("strategy", "VALUE")
                .put("reason", "test"));
        assertTrue(out.isError());
        assertTrue(out.content().contains("15000-300000"), out.content());
    }

    @Test
    void europatipsetPromptHasItsOwnNotes() {
        String prompt = AgentPrompts.system("Europatipset", 192, 5, 80, 15_000, 300_000, false, 0);
        assertTrue(prompt.contains("MATCHIQ:s Europatipset-agent"));
        assertTrue(prompt.contains("192 enkelrader"));
        assertTrue(prompt.contains("15000–300000 kr"));
        assertTrue(prompt.contains("## Europatipset"));
        assertFalse(AgentPrompts.system("Stryktipset", 512, 5, 80, 50_000, 1_000_000, false, 0).contains("## Europatipset"));
        assertTrue(AgentPrompts.fullInstruction("Europatipset", 192).contains("Europatipset"));
        assertTrue(AgentPrompts.lessonSystem("Europatipset").contains("Europatipset-agent"));
    }

    @Test
    void promptMentionsWebSearchOnlyWhenAvailable() {
        assertTrue(AgentPrompts.system(512, 5, 80, 50_000, 1_000_000, true, 20).contains("known=false"));
        assertTrue(AgentPrompts.system(512, 5, 80, 50_000, 1_000_000, true, 20).contains("Högst 20 sökningar"));
        assertFalse(AgentPrompts.system(512, 5, 80, 50_000, 1_000_000, false, 20).contains("Webbsökning"));
    }

    @Test
    void promptStatesTodaysDateSoTheAgentDoesNotTreatTheRoundAsFuture() {
        String prompt = AgentPrompts.system("Stryktipset", 512, 5, 80, 50_000, 1_000_000, true, 20,
                java.time.LocalDate.of(2026, 11, 28));
        assertTrue(prompt.contains("Idag är det lördag 28 november 2026"), prompt);
        assertTrue(prompt.contains("Avstå aldrig från att söka"));
        assertTrue(prompt.contains("homeForm/awayForm"));
    }

    @Test
    void roundCarriesBothTeamsFormAndTheNewsSource() {
        JsonNode round = read(tools.forRun(ctx).execute("get_round", obj()).content());
        JsonNode first = round.path("matches").get(0);
        assertTrue(first.has("homeForm") && first.has("awayForm"), first.toString());
        assertEquals(first.path("home").asText(), first.path("homeForm").path("team").asText());
        assertTrue(round.path("newsSource").asText().startsWith("get_team_news"), round.path("newsSource").asText());
    }

    private int ids;

    private AgentLlm.ToolCall call(String name, JsonNode input) {
        return new AgentLlm.ToolCall("t" + (++ids), name, input);
    }

    private static AgentLlm.LlmTurn turn(AgentLlm.ToolCall... calls) {
        return new AgentLlm.LlmTurn("", List.of(calls), "tool_use", 100, 20, null);
    }

    private static AgentLlm.LlmTurn done(String text) {
        return new AgentLlm.LlmTurn(text, List.of(), "end_turn", 100, 20, null);
    }

    private static AgentLlm.ToolResult lastToolResult(List<AgentLlm.LlmMessage> conv) {
        AgentLlm.ToolResults r = (AgentLlm.ToolResults) conv.get(conv.size() - 1);
        return r.results().get(r.results().size() - 1);
    }

    private JsonNode lastResult(FakeLlm llm, String tool) {
        List<AgentLlm.LlmMessage> conv = llm.seen.get(llm.seen.size() - 1);
        Map<String, String> names = new HashMap<>();
        JsonNode found = null;
        for (AgentLlm.LlmMessage m : conv) {
            if (m instanceof AgentLlm.AssistantTurn a) a.turn().toolCalls().forEach(c -> names.put(c.id(), c.name()));
            if (m instanceof AgentLlm.ToolResults r) {
                for (AgentLlm.ToolResult res : r.results()) {
                    if (tool.equals(names.get(res.toolCallId()))) {
                        try {
                            found = mapper.readTree(res.content());
                        } catch (Exception e) {
                            fail(e);
                        }
                    }
                }
            }
        }
        assertNotNull(found);
        return found;
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ObjectNode obj() {
        return mapper.createObjectNode();
    }

    private ObjectNode assessment(int matchNo, double p1, double px, double p2, String reason) {
        return obj().put("matchNo", matchNo).put("p1", p1).put("pX", px).put("p2", p2)
                .put("adjustmentReason", reason).put("summary", "Test.");
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }

    // ---- in-memory repositories ----

    private MatchAssessmentRepository assessmentRepo() {
        MatchAssessmentRepository repo = mock(MatchAssessmentRepository.class);
        when(repo.save(any())).thenAnswer(i -> {
            MatchAssessment a = i.getArgument(0);
            assessments.put(a.getRunId() + "-" + a.getEventNumber(), a);
            return a;
        });
        when(repo.findByRunIdAndEventNumber(anyLong(), anyInt())).thenAnswer(i ->
                Optional.ofNullable(assessments.get(i.getArgument(0) + "-" + i.getArgument(1))));
        when(repo.findByRunIdOrderByEventNumberAsc(anyLong())).thenAnswer(i -> assessments.values().stream()
                .filter(a -> a.getRunId().equals(i.getArgument(0)))
                .sorted(Comparator.comparing(MatchAssessment::getEventNumber)).toList());
        return repo;
    }

    private SystemProposalRepository proposalRepo() {
        SystemProposalRepository repo = mock(SystemProposalRepository.class);
        when(repo.save(any())).thenAnswer(i -> {
            SystemProposal p = i.getArgument(0);
            if (p.getId() == null) {
                p.setId((long) proposals.size() + 100);
                proposals.add(p);
            }
            return p;
        });
        when(repo.findByRunId(anyLong())).thenAnswer(i -> proposals.stream()
                .filter(p -> p.getRunId().equals(i.getArgument(0))).findFirst());
        doAnswer(i -> proposals.remove((SystemProposal) i.getArgument(0))).when(repo).delete(any());
        return repo;
    }

    @SuppressWarnings("unchecked")
    private CouponRowRepository couponRowRepo() {
        CouponRowRepository repo = mock(CouponRowRepository.class);
        when(repo.saveAll(any())).thenAnswer(i -> {
            List<CouponRow> list = new ArrayList<>((Collection<CouponRow>) i.getArgument(0));
            couponRows.addAll(list);
            return list;
        });
        when(repo.findByProposalIdOrderBySeqAsc(anyLong())).thenAnswer(i -> couponRows.stream()
                .filter(r -> r.getProposalId().equals(i.getArgument(0))).toList());
        doAnswer(i -> couponRows.removeIf(r -> r.getProposalId().equals(i.getArgument(0))))
                .when(repo).deleteByProposalId(anyLong());
        return repo;
    }

    @SuppressWarnings("unchecked")
    private SystemPickRepository pickRepo() {
        SystemPickRepository repo = mock(SystemPickRepository.class);
        when(repo.saveAll(any())).thenAnswer(i -> {
            List<SystemPick> list = new ArrayList<>((Collection<SystemPick>) i.getArgument(0));
            picks.addAll(list);
            return list;
        });
        when(repo.findByProposalIdOrderByEventNumberAsc(anyLong())).thenAnswer(i -> picks.stream()
                .filter(p -> p.getProposalId().equals(i.getArgument(0))).toList());
        doAnswer(i -> picks.removeAll((Collection<SystemPick>) i.getArgument(0))).when(repo).deleteAll(any(Iterable.class));
        return repo;
    }
}
