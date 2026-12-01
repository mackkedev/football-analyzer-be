package com.footballanalyzer.service.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.agent.AgentProviders.TeamFormInfo;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNews;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNewsProvider;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.repository.CouponRowRepository;
import com.footballanalyzer.repository.MatchAssessmentRepository;
import com.footballanalyzer.repository.SystemPickRepository;
import com.footballanalyzer.repository.SystemProposalRepository;
import com.footballanalyzer.service.agent.llm.AgentLlm.ToolSpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/**
 * The only tools the agent has (Stryktipset and Europatipset). Reading tools return data from providers and snapshots; writing tools
 * validate in code (the ±5 pp rule, sums, budget) and return an error the agent has to fix. None can place a bet.
 */
@Component
@RequiredArgsConstructor
public class AgentTools {

    public static final List<String> SIGNS = List.of("1", "X", "2");

    private final AgentProperties props;
    private final ObjectMapper objectMapper;
    private final TeamNewsProvider teamNewsProvider;
    private final MatchAssessmentRepository assessmentRepository;
    private final SystemProposalRepository proposalRepository;
    private final SystemPickRepository pickRepository;
    private final CouponRowRepository couponRowRepository;
    private final CouponBuilder couponBuilder;
    private final LessonService lessonService;

    /** Thrown for input the agent must correct; sent back as an is_error tool result. */
    public static class ToolError extends RuntimeException {
        public ToolError(String message) {
            super(message);
        }
    }

    public record ToolOutcome(String content, boolean isError) {}

    /** Executes tool calls for one run. */
    public interface ToolExecutor {
        List<ToolSpec> specs();

        ToolOutcome execute(String name, JsonNode input);
    }

    /** Everything the tools of one run work on. Previous* are Friday's data during the Saturday check. */
    public record RunContext(AgentRun run, StryktipsetDraw draw, List<StryktipsetEvent> events,
                             List<StreckSnapshot> streck, List<OddsSnapshot> odds,
                             List<MatchAssessment> previousAssessments, List<SystemPick> previousPicks,
                             List<StreckSnapshot> previousStreck) {}

    public ToolExecutor forRun(RunContext ctx) {
        return new Executor(ctx);
    }

    // ==========================================
    // Tool definitions
    // ==========================================

    /** Tools for the Stryktipset settings (coupon size and payout floor bounds). */
    public List<ToolSpec> specs() {
        return specs(props.product(TipsProduct.STRYKTIPSET));
    }

    public List<ToolSpec> specs(AgentProperties.Product settings) {
        Map<String, Object> matchNo = Map.of("type", "integer", "minimum", 1, "maximum", 13,
                "description", "Matchnummer 1-13 på kupongen");
        Map<String, Object> team = Map.of("type", "string", "description", "Lagnamnet exakt som i get_round");
        Map<String, Object> pct = Map.of("type", "number", "minimum", 0, "maximum", 100);
        Map<String, Object> pickItem = Map.of("type", "object", "properties", Map.of(
                "matchNo", matchNo,
                "sign", Map.of("type", "string", "enum", SIGNS),
                "note", Map.of("type", "string")), "required", List.of("matchNo", "sign", "note"));
        Map<String, Object> watchItem = Map.of("type", "object", "properties", Map.of(
                "matchNo", matchNo,
                "note", Map.of("type", "string")), "required", List.of("matchNo", "note"));

        Map<String, Object> spikeItem = Map.of("type", "object", "properties", Map.of(
                "matchNo", matchNo,
                "sign", Map.of("type", "string", "enum", SIGNS)), "required", List.of("matchNo", "sign"));
        Map<String, Object> excludedItem = Map.of("type", "object", "properties", Map.of(
                "matchNo", matchNo,
                "signs", Map.of("type", "string", "description", "Ett eller två tecken som ingen rad får ha, t.ex. \"2\" eller \"1X\"")),
                "required", List.of("matchNo", "signs"));

        return List.of(
                new ToolSpec("get_lessons", "Dina lärdomar: efteranalyser av tidigare omgångar (egna misstag, folkets "
                        + "misstag), ditt resultat hittills och var Svenska folket historiskt över- och understreckar "
                        + "(per streckintervall, per tecken och för favoriter).", Map.of(), List.of()),
                new ToolSpec("get_round", "Kupongen: produkt, omgång, spelstopp och de 13 matcherna i ordning, med "
                        + "båda lagens form (homeForm/awayForm: senaste fem med motstånd och resultat, tabellplats) "
                        + "och vilken nyhetskälla som finns (newsSource). Vid kontrollen även analysens bedömning (fridayAssessment) och valda tecken (fridaySigns) per match.",
                        Map.of(), List.of()),
                new ToolSpec("get_streck", "Svenska Folket (streck) i procent för en match, med tidpunkt. "
                        + "Vid kontrollen även analysens streck.",
                        Map.of("matchNo", matchNo), List.of("matchNo")),
                new ToolSpec("get_odds", "1X2-odds för en match och marknadens marginalfria sannolikhet i procent.",
                        Map.of("matchNo", matchNo), List.of("matchNo")),
                new ToolSpec("get_team_news", "Skador, avstängningar och övriga nyheter för ett lag. known=false betyder "
                        + "att uppgifterna saknas.", Map.of("team", team), List.of("team")),
                new ToolSpec("get_form", "Formen (senaste fem: V/O/F, senaste sist) och tabellplacering för ett lag.",
                        Map.of("team", team), List.of("team")),
                new ToolSpec("save_assessment", "Spara din sannolikhet i procent för en match. Varje tecken får avvika högst "
                        + "±" + fmt(props.getMaxAdjustmentPp()) + " procentenheter från marknaden och summan ska vara 100. "
                        + "Anropa igen för att rätta.",
                        new LinkedHashMap<>(Map.of(
                                "matchNo", matchNo, "p1", pct, "pX", pct, "p2", pct,
                                "adjustmentReason", Map.of("type", "string",
                                        "description", "Varför du avviker från marknaden (tom om ingen justering)"),
                                "summary", Map.of("type", "string", "description", "Motivering, 1-2 meningar"),
                                "uncertain", Map.of("type", "boolean",
                                        "description", "true om viktiga uppgifter saknas eller är osäkra"))),
                        List.of("matchNo", "p1", "pX", "p2", "adjustmentReason", "summary")),
                new ToolSpec("build_coupon", "Bygger den reducerade kupongen: " + settings.getBudgetSek() + " enkelrader "
                        + "valda deterministiskt utifrån dina sparade bedömningar, strecken och ramen du anger. Varje rad "
                        + "har en beräknad 13-rättsutdelning på minst payoutFloor. Kräver bedömning för alla matcher. "
                        + "Anropa igen med en annan ram för att bygga om.",
                        new LinkedHashMap<>(Map.of(
                                "payoutFloor", Map.of("type", "integer", "minimum", settings.getMinPayoutFloor(),
                                        "maximum", settings.getMaxPayoutFloor(), "description", "Lägsta beräknade utdelning per rad (kr)"),
                                "strategy", Map.of("type", "string", "enum", List.of("VALUE", "SOLO"),
                                        "description", "VALUE = högst chans × utdelning, SOLO = störst chans att vara ensam om 13"),
                                "spikes", Map.of("type", "array", "items", spikeItem, "description", "Tecken som alla rader har"),
                                "excluded", Map.of("type", "array", "items", excludedItem, "description", "Rödmarkerade tecken"),
                                "reason", Map.of("type", "string", "description", "Varför den här ramen, 1-3 meningar"))),
                        List.of("payoutFloor", "strategy", "spikes", "excluded", "reason")),
                new ToolSpec("save_report", "Sparar veckans rapport till kupongen som byggts.",
                        Map.of("headline", Map.of("type", "string", "description", "En mening om veckans system"),
                                "bestValue", Map.of("type", "array", "items", pickItem,
                                        "description", "De mest understreckade tecknen"),
                                "overstreckade", Map.of("type", "array", "items", pickItem,
                                        "description", "De mest överstreckade favoriterna"),
                                "watchlist", Map.of("type", "array", "items", watchItem,
                                        "description", "Matcher att hålla koll på (osäkra uppgifter, nyheter före spelstopp)")),
                        List.of("headline", "bestValue", "overstreckade", "watchlist"))
        );
    }

    // ==========================================
    // Execution
    // ==========================================

    private class Executor implements ToolExecutor {
        private final RunContext ctx;
        /** Team news and form the agent fetched, attached to the assessments so the page can show them. */
        private final Map<String, TeamNews> news = new HashMap<>();
        private final Map<String, TeamFormInfo> form = new HashMap<>();

        private final AgentProperties.Product settings;

        Executor(RunContext ctx) {
            this.ctx = ctx;
            this.settings = props.product(ctx.draw().getProduct());
        }

        @Override
        public List<ToolSpec> specs() {
            return AgentTools.this.specs(settings);
        }

        @Override
        public ToolOutcome execute(String name, JsonNode input) {
            try {
                JsonNode in = input == null ? objectMapper.createObjectNode() : input;
                Object result = switch (name) {
                    case "get_lessons" -> lessonService.memory(ctx.draw().getId(), ctx.draw().getProduct());
                    case "get_round" -> getRound();
                    case "get_streck" -> getStreck(matchNo(in));
                    case "get_odds" -> getOdds(matchNo(in));
                    case "get_team_news" -> getTeamNews(team(in));
                    case "get_form" -> getForm(team(in));
                    case "save_assessment" -> saveAssessment(in);
                    case "build_coupon" -> buildCoupon(in);
                    case "save_report" -> saveReport(in);
                    default -> throw new ToolError("Okänt verktyg: " + name + ".");
                };
                return new ToolOutcome(objectMapper.writeValueAsString(result), false);
            } catch (ToolError e) {
                return new ToolOutcome("FEL: " + e.getMessage(), true);
            } catch (Exception e) {
                return new ToolOutcome("FEL: internt fel i verktyget (" + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + ").", true);
            }
        }

        private ObjectNode getRound() {
            ObjectNode out = objectMapper.createObjectNode();
            out.put("roundId", ctx.draw().getId());
            out.put("product", TipsProduct.displayName(ctx.draw().getProduct()));
            out.put("drawNumber", ctx.draw().getDrawNumber());
            out.put("spelstopp", String.valueOf(ctx.draw().getRegCloseTime()));
            out.put("runKind", ctx.run().getKind().name());
            out.put("couponRows", settings.getBudgetSek());
            out.put("payoutFloorMinKr", settings.getMinPayoutFloor());
            out.put("payoutFloorMaxKr", settings.getMaxPayoutFloor());
            boolean newsSource = teamNewsProvider.newsSourceConfigured();
            out.put("newsSource", newsSource
                    ? "get_team_news (skador och avstängningar)"
                    : props.getWebSearch().isEnabled()
                            ? "ingen – get_team_news har inga nyheter; sök skador och avstängningar på webben"
                            : "ingen – skador och avstängningar är okända");
            ArrayNode matches = out.putArray("matches");
            for (StryktipsetEvent e : ctx.events()) {
                ObjectNode m = matches.addObject();
                m.put("matchNo", e.getEventNumber());
                m.put("home", e.getHomeTeam());
                m.put("away", e.getAwayTeam());
                m.put("league", e.getLeagueName());
                m.put("kickoff", String.valueOf(e.getKickoffTime()));
                // Form for both teams up front (from our own database, no external call), so it is always weighed
                m.set("homeForm", objectMapper.valueToTree(safeForm(e.getHomeTeam())));
                m.set("awayForm", objectMapper.valueToTree(safeForm(e.getAwayTeam())));
                previousAssessment(e.getEventNumber()).ifPresent(a -> {
                    ObjectNode prev = m.putObject("fridayAssessment");
                    prev.set("probability", percents(a.probabilities()));
                    prev.put("summary", a.getSummary());
                });
                previousPick(e.getEventNumber()).ifPresent(p -> m.put("fridaySigns", p.getSigns()));
            }
            return out;
        }

        private ObjectNode getStreck(int matchNo) {
            StreckSnapshot s = streck(matchNo);
            ObjectNode out = objectMapper.createObjectNode();
            out.put("matchNo", matchNo);
            out.set("streck", percents(s.fractions()));
            out.put("capturedAt", String.valueOf(s.getCapturedAt()));
            out.put("source", s.getSource());
            ctx.previousStreck().stream().filter(p -> p.getEventNumber() == matchNo).findFirst().ifPresent(p -> {
                out.set("fridayStreck", percents(p.fractions()));
                out.put("fridayCapturedAt", String.valueOf(p.getCapturedAt()));
            });
            return out;
        }

        private ObjectNode getOdds(int matchNo) {
            ObjectNode out = objectMapper.createObjectNode();
            out.put("matchNo", matchNo);
            Optional<OddsSnapshot> odds = odds(matchNo);
            if (odds.isPresent()) {
                OddsSnapshot o = odds.get();
                ObjectNode raw = out.putObject("odds");
                raw.put("1", o.getOdds1().doubleValue());
                raw.put("X", o.getOddsX().doubleValue());
                raw.put("2", o.getOdds2().doubleValue());
                double overround = 1 / o.getOdds1().doubleValue() + 1 / o.getOddsX().doubleValue() + 1 / o.getOdds2().doubleValue();
                out.put("marginPercent", round1((overround - 1) * 100));
                out.set("marketProbability", percents(o.probabilities()));
                out.put("source", o.getSource());
            } else {
                out.putNull("odds");
                out.set("marketProbability", percents(streck(matchNo).fractions()));
                out.put("source", "odds saknas – marknaden sätts lika med strecken");
                out.put("uncertain", true);
            }
            return out;
        }

        private Object getTeamNews(String team) {
            TeamNews n = teamNewsProvider.news(team);
            news.put(team, n);
            if (n.known() || !props.getWebSearch().isEnabled()) return n;
            // No data from the news source: point the agent to web search (offered only when it is available)
            ObjectNode out = objectMapper.valueToTree(n);
            out.put("hint", "Inga nyheter från nyhetskällan. Har du webbsökning kan du söka efter skador och "
                    + "avstängningar för laget; ange källan i adjustmentReason.");
            return out;
        }

        private TeamFormInfo getForm(String team) {
            TeamFormInfo f = teamNewsProvider.form(team);
            form.put(team, f);
            return f;
        }

        /** get_form for get_round: a failing lookup leaves the form unknown instead of failing the whole round. */
        private TeamFormInfo safeForm(String team) {
            try {
                return getForm(team);
            } catch (Exception ex) {
                TeamFormInfo f = TeamFormInfo.unknown(team, "Formen kunde inte hämtas (" + ex.getClass().getSimpleName() + ").");
                form.put(team, f);
                return f;
            }
        }

        private ObjectNode saveAssessment(JsonNode in) {
            int matchNo = matchNo(in);
            double[] p = {number(in, "p1"), number(in, "pX"), number(in, "p2")};
            double sum = p[0] + p[1] + p[2];
            if (Math.abs(sum - 100) > 0.5) {
                throw new ToolError("Match " + matchNo + ": summan blir " + round1(sum) + " %, ska vara 100 %. Rätta och spara igen.");
            }
            double[] market = marketProbability(matchNo);
            List<String> violations = new ArrayList<>();
            double maxDeviation = 0;
            for (int i = 0; i < 3; i++) {
                if (p[i] < 0) throw new ToolError("Match " + matchNo + ": negativ sannolikhet för " + SIGNS.get(i) + ".");
                double deviation = p[i] - market[i] * 100;
                maxDeviation = Math.max(maxDeviation, Math.abs(deviation));
                if (Math.abs(deviation) > props.getMaxAdjustmentPp() + 1e-9) {
                    violations.add(SIGNS.get(i) + ": " + round1(p[i]) + " % mot marknadens " + round1(market[i] * 100)
                            + " % (" + (deviation > 0 ? "+" : "") + round1(deviation) + ")");
                }
            }
            if (!violations.isEmpty()) {
                throw new ToolError("Match " + matchNo + ": högst ±" + fmt(props.getMaxAdjustmentPp())
                        + " procentenheter från marknaden är tillåtet. " + String.join("; ", violations) + ".");
            }
            String reason = text(in, "adjustmentReason");
            if (maxDeviation > 0.5 && (reason == null || reason.isBlank())) {
                throw new ToolError("Match " + matchNo + ": du avviker från marknaden men adjustmentReason är tom.");
            }

            MatchAssessment a = assessmentRepository.findByRunIdAndEventNumber(ctx.run().getId(), matchNo)
                    .orElseGet(MatchAssessment::new);
            a.setRunId(ctx.run().getId());
            a.setDrawId(ctx.draw().getId());
            a.setEventNumber(matchNo);
            a.setMarketP1(prob(market[0]));
            a.setMarketPX(prob(market[1]));
            a.setMarketP2(prob(market[2]));
            a.setP1(prob(p[0] / sum));
            a.setPX(prob(p[1] / sum));
            a.setP2(prob(p[2] / sum));
            a.setAdjustmentReason(reason == null || reason.isBlank() ? null : reason);
            a.setSummary(text(in, "summary"));
            a.setUncertain(in.path("uncertain").asBoolean(false) || odds(matchNo).isEmpty());
            a.setNewsJson(newsJson(event(matchNo)));
            a.setCreatedAt(LocalDateTime.now());
            assessmentRepository.save(a);

            ObjectNode out = objectMapper.createObjectNode();
            out.put("saved", true);
            out.put("matchNo", matchNo);
            out.put("assessed", assessmentRepository.findByRunIdOrderByEventNumberAsc(ctx.run().getId()).size());
            out.put("of", ctx.events().size());
            return out;
        }

        private ObjectNode buildCoupon(JsonNode in) {
            if (!in.path("payoutFloor").canConvertToLong()) throw new ToolError("payoutFloor saknas (heltal i kr).");
            long floor = in.path("payoutFloor").asLong();
            if (floor < settings.getMinPayoutFloor() || floor > settings.getMaxPayoutFloor()) {
                throw new ToolError("payoutFloor måste vara " + settings.getMinPayoutFloor() + "-" + settings.getMaxPayoutFloor()
                        + " kr, fick " + floor + ".");
            }
            CouponBuilder.CouponStrategy strategy;
            try {
                strategy = CouponBuilder.CouponStrategy.valueOf(in.path("strategy").asText("VALUE").trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new ToolError("strategy måste vara VALUE eller SOLO.");
            }
            List<MatchAssessment> assessments = assessmentRepository.findByRunIdOrderByEventNumberAsc(ctx.run().getId());
            Set<Integer> done = new HashSet<>();
            assessments.forEach(a -> done.add(a.getEventNumber()));
            List<Integer> missing = ctx.events().stream().map(StryktipsetEvent::getEventNumber)
                    .filter(no -> !done.contains(no)).toList();
            if (!missing.isEmpty()) {
                throw new ToolError("Bedömning saknas för match " + missing + ". Spara dem med save_assessment först.");
            }
            int n = ctx.events().size();
            double[][] probs = new double[n][];
            double[][] streck = new double[n][];
            for (int m = 0; m < n; m++) {
                int eventNumber = ctx.events().get(m).getEventNumber();
                probs[m] = assessments.stream().filter(a -> a.getEventNumber() == eventNumber).findFirst().orElseThrow()
                        .probabilities();
                streck[m] = streck(eventNumber).fractions();
            }

            // Frame: spikes and rödmarkerade signs, validated in code
            int[] spikes = new int[n];
            Arrays.fill(spikes, -1);
            List<String> spikeText = new ArrayList<>();
            for (JsonNode s : array(in, "spikes")) {
                int matchNo = matchNo(s);
                int m = index(matchNo);
                int idx = SIGNS.indexOf(s.path("sign").asText("").trim().toUpperCase());
                if (idx < 0) throw new ToolError("spikes: tecknet måste vara 1, X eller 2 (match " + matchNo + ").");
                if (spikes[m] >= 0) throw new ToolError("spikes: match " + matchNo + " är spikad två gånger.");
                if (!CouponBuilder.spikeAllowed(probs[m][idx], streck[m][idx])) {
                    throw new ToolError(String.format(Locale.ROOT, "Spik på %s i match %d är inte tillåten: chans %.0f %% "
                                    + "och värdekvot %.2f (kräver kvot ≥ %.2f eller chans ≥ %.0f %%).", SIGNS.get(idx), matchNo,
                            probs[m][idx] * 100, probs[m][idx] / Math.max(streck[m][idx], CouponBuilder.MIN_STRECK),
                            CouponBuilder.SPIKE_MIN_VALUE_RATIO, CouponBuilder.SPIKE_MIN_PROBABILITY * 100));
                }
                spikes[m] = idx;
                spikeText.add(matchNo + ":" + SIGNS.get(idx));
            }
            boolean[][] excluded = new boolean[n][3];
            List<String> excludedText = new ArrayList<>();
            for (JsonNode x : array(in, "excluded")) {
                int matchNo = matchNo(x);
                int m = index(matchNo);
                String signs = x.path("signs").asText("").trim().toUpperCase();
                if (signs.isEmpty() || signs.length() > 2 || !signs.chars().allMatch(c -> "1X2".indexOf(c) >= 0)
                        || signs.chars().distinct().count() != signs.length()) {
                    throw new ToolError("excluded: match " + matchNo + " måste ha ett eller två olika tecken (1, X, 2).");
                }
                if (spikes[m] >= 0) throw new ToolError("excluded: match " + matchNo + " är redan spikad.");
                for (char c : signs.toCharArray()) excluded[m][SIGNS.indexOf(String.valueOf(c))] = true;
                excludedText.add(matchNo + ":" + signs);
            }

            CouponBuilder.Coupon coupon = couponBuilder.build(ctx.draw(), probs, streck,
                    new CouponBuilder.Frame(spikes, excluded, floor, strategy), settings.getBudgetSek());
            if (coupon.rows().isEmpty()) {
                throw new ToolError("Inga rader når utdelningsgolvet " + floor + " kr med den här ramen. Sänk golvet "
                        + "eller ta bort spikar/rödmarkeringar.");
            }

            // One coupon per run: building again replaces it
            proposalRepository.findByRunId(ctx.run().getId()).ifPresent(old -> {
                pickRepository.deleteAll(pickRepository.findByProposalIdOrderByEventNumberAsc(old.getId()));
                couponRowRepository.deleteByProposalId(old.getId());
                proposalRepository.delete(old);
                proposalRepository.flush();
            });
            int cost = coupon.cost();
            SystemProposal proposal = proposalRepository.save(SystemProposal.builder()
                    .runId(ctx.run().getId())
                    .drawId(ctx.draw().getId())
                    .kind(ctx.run().getKind().name())
                    .rowsCount(cost)
                    .costSek(cost)
                    .budgetSek(settings.getBudgetSek())
                    .p13(BigDecimal.valueOf(coupon.probabilityOf13()).setScale(10, RoundingMode.HALF_UP))
                    .valueIndex(BigDecimal.valueOf(coupon.expectedReturn() / cost).setScale(4, RoundingMode.HALF_UP))
                    .alpha(BigDecimal.ZERO)
                    .strategy(strategy.name())
                    .payoutFloor(floor)
                    .spikes(String.join(", ", spikeText))
                    .excluded(String.join(", ", excludedText))
                    .couponReason(text(in, "reason"))
                    .expectedReturn(BigDecimal.valueOf(coupon.expectedReturn()).setScale(2, RoundingMode.HALF_UP))
                    .soloP13(BigDecimal.valueOf(coupon.soloProbabilityOf13()).setScale(10, RoundingMode.HALF_UP))
                    .minPayout(coupon.minPayout())
                    .maxPayout(coupon.maxPayout())
                    .netSaleUsed(coupon.netSale())
                    .streckCapturedAt(ctx.streck().isEmpty() ? null : ctx.streck().get(0).getCapturedAt())
                    .createdAt(LocalDateTime.now())
                    .build());

            List<SystemPick> picks = new ArrayList<>();
            for (int m = 0; m < n; m++) {
                int[] c = coupon.signCounts()[m];
                StringBuilder used = new StringBuilder();
                double cp = 0, cs = 0;
                for (int i = 0; i < 3; i++) {
                    if (c[i] == 0) continue;
                    used.append(SIGNS.get(i));
                    cp += probs[m][i];
                    cs += streck[m][i];
                }
                picks.add(SystemPick.builder().proposalId(proposal.getId()).eventNumber(ctx.events().get(m).getEventNumber())
                        .signs(used.toString()).pickType(used.length() == 1 ? "SPIK" : used.length() == 2 ? "HALV" : "HEL")
                        .coveredP(prob(Math.min(1, cp))).coveredStreck(prob(Math.min(1, cs)))
                        .rows1(c[0]).rowsX(c[1]).rows2(c[2]).build());
            }
            pickRepository.saveAll(picks);
            List<CouponRow> rows = new ArrayList<>();
            for (int i = 0; i < coupon.rows().size(); i++) {
                CouponBuilder.Row r = coupon.rows().get(i);
                rows.add(CouponRow.builder().proposalId(proposal.getId()).seq(i + 1).signs(r.signs())
                        .probability(BigDecimal.valueOf(r.probability()).setScale(12, RoundingMode.HALF_UP))
                        .estPayout(r.estPayout())
                        .aloneChance(BigDecimal.valueOf(r.aloneChance()).setScale(4, RoundingMode.HALF_UP)).build());
            }
            couponRowRepository.saveAll(rows);

            ObjectNode out = objectMapper.createObjectNode();
            out.put("rows", cost);
            out.put("costKr", cost);
            out.put("strategy", strategy.name());
            out.put("payoutFloorKr", floor);
            out.put("probabilityOf13Percent", coupon.probabilityOf13() * 100);
            out.put("oneIn", coupon.probabilityOf13() > 0 ? Math.round(1 / coupon.probabilityOf13()) : 0);
            out.put("probabilityOf13AlonePercent", coupon.soloProbabilityOf13() * 100);
            out.put("expected13ReturnPerKr", round3(coupon.expectedReturn() / cost));
            out.put("estimatedPayoutMinKr", coupon.minPayout());
            out.put("estimatedPayoutMaxKr", coupon.maxPayout());
            out.put("turnoverUsedKr", coupon.netSale());
            out.set("notes", objectMapper.valueToTree(coupon.notes()));
            ArrayNode arr = out.putArray("rowsPerSign");
            for (int m = 0; m < n; m++) {
                int[] c = coupon.signCounts()[m];
                arr.addObject().put("matchNo", ctx.events().get(m).getEventNumber())
                        .put("1", c[0]).put("X", c[1]).put("2", c[2]);
            }
            return out;
        }

        private int index(int matchNo) {
            for (int i = 0; i < ctx.events().size(); i++) {
                if (ctx.events().get(i).getEventNumber() == matchNo) return i;
            }
            throw new ToolError("Match " + matchNo + " finns inte på kupongen.");
        }

        private ObjectNode saveReport(JsonNode in) {
            SystemProposal proposal = proposalRepository.findByRunId(ctx.run().getId())
                    .orElseThrow(() -> new ToolError("Ingen kupong byggd än. Kör build_coupon först."));
            String headline = text(in, "headline");
            if (headline == null || headline.isBlank()) throw new ToolError("headline saknas.");
            proposal.setHeadline(headline);
            proposal.setBestValueJson(write(signItems(in.path("bestValue"), "bestValue")));
            proposal.setOverstreckadeJson(write(signItems(in.path("overstreckade"), "overstreckade")));
            proposal.setWatchlistJson(write(watchItems(in.path("watchlist"))));
            proposalRepository.save(proposal);
            ObjectNode out = objectMapper.createObjectNode();
            out.put("saved", true);
            return out;
        }

        /** Value items, enriched in code with the probability, streck and value ratio of the sign. */
        private ArrayNode signItems(JsonNode items, String field) {
            if (!items.isArray()) throw new ToolError(field + " måste vara en lista.");
            ArrayNode out = objectMapper.createArrayNode();
            for (JsonNode item : items) {
                int matchNo = matchNo(item);
                String sign = item.path("sign").asText("");
                int idx = SIGNS.indexOf(sign);
                if (idx < 0) throw new ToolError(field + ": tecknet måste vara 1, X eller 2 (match " + matchNo + ").");
                ObjectNode n = out.addObject();
                n.put("matchNo", matchNo);
                n.put("sign", sign);
                n.put("note", item.path("note").asText(""));
                StryktipsetEvent e = event(matchNo);
                n.put("match", e.getHomeTeam() + " – " + e.getAwayTeam());
                double s = streck(matchNo).fractions()[idx];
                Optional<MatchAssessment> a = assessmentRepository.findByRunIdAndEventNumber(ctx.run().getId(), matchNo);
                double p = a.map(x -> x.probabilities()[idx]).orElse(marketProbability(matchNo)[idx]);
                n.put("probability", round4(p));
                n.put("streck", round4(s));
                n.put("valueRatio", round3(p / Math.max(s, CouponBuilder.MIN_STRECK)));
            }
            return out;
        }

        private ArrayNode watchItems(JsonNode items) {
            if (!items.isArray()) throw new ToolError("watchlist måste vara en lista.");
            ArrayNode out = objectMapper.createArrayNode();
            for (JsonNode item : items) {
                int matchNo = matchNo(item);
                StryktipsetEvent e = event(matchNo);
                ObjectNode n = out.addObject();
                n.put("matchNo", matchNo);
                n.put("match", e.getHomeTeam() + " – " + e.getAwayTeam());
                n.put("note", item.path("note").asText(""));
            }
            return out;
        }

        // ---- helpers bound to the run ----

        private StryktipsetEvent event(int matchNo) {
            return ctx.events().stream().filter(e -> e.getEventNumber() == matchNo).findFirst()
                    .orElseThrow(() -> new ToolError("Match " + matchNo + " finns inte på kupongen."));
        }

        private StreckSnapshot streck(int matchNo) {
            event(matchNo);
            return ctx.streck().stream().filter(s -> s.getEventNumber() == matchNo).findFirst()
                    .orElseThrow(() -> new ToolError("Streck saknas för match " + matchNo + "."));
        }

        private Optional<OddsSnapshot> odds(int matchNo) {
            return ctx.odds().stream().filter(o -> o.getEventNumber() == matchNo).findFirst();
        }

        /** Margin-free odds probability, or the streck when odds are missing (the assessment is then uncertain). */
        private double[] marketProbability(int matchNo) {
            return odds(matchNo).map(OddsSnapshot::probabilities).orElseGet(() -> streck(matchNo).fractions());
        }

        private Optional<MatchAssessment> previousAssessment(int matchNo) {
            return ctx.previousAssessments().stream().filter(a -> a.getEventNumber() == matchNo).findFirst();
        }

        private Optional<SystemPick> previousPick(int matchNo) {
            return ctx.previousPicks().stream().filter(p -> p.getEventNumber() == matchNo).findFirst();
        }

        private String team(JsonNode in) {
            String team = text(in, "team");
            if (team == null || team.isBlank()) throw new ToolError("team saknas.");
            boolean onCoupon = ctx.events().stream()
                    .anyMatch(e -> team.equalsIgnoreCase(e.getHomeTeam()) || team.equalsIgnoreCase(e.getAwayTeam()));
            if (!onCoupon) throw new ToolError("Laget '" + team + "' finns inte på kupongen. Använd namnet från get_round.");
            return ctx.events().stream()
                    .flatMap(e -> java.util.stream.Stream.of(e.getHomeTeam(), e.getAwayTeam()))
                    .filter(team::equalsIgnoreCase).findFirst().orElse(team);
        }

        private String newsJson(StryktipsetEvent e) {
            ObjectNode n = objectMapper.createObjectNode();
            for (Map.Entry<String, String> side : Map.of("home", e.getHomeTeam(), "away", e.getAwayTeam()).entrySet()) {
                ObjectNode t = n.putObject(side.getKey());
                t.put("team", side.getValue());
                if (news.containsKey(side.getValue())) t.set("news", objectMapper.valueToTree(news.get(side.getValue())));
                if (form.containsKey(side.getValue())) t.set("form", objectMapper.valueToTree(form.get(side.getValue())));
            }
            return write(n);
        }
    }

    // ==========================================
    // Static helpers
    // ==========================================

    private static int matchNo(JsonNode in) {
        JsonNode n = in.path("matchNo");
        if (!n.canConvertToInt()) throw new ToolError("matchNo saknas (heltal 1-13).");
        return n.asInt();
    }

    private static final JsonNode EMPTY_ARRAY = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();

    private static JsonNode array(JsonNode in, String field) {
        JsonNode n = in.path(field);
        if (n.isMissingNode() || n.isNull()) return EMPTY_ARRAY;
        if (!n.isArray()) throw new ToolError(field + " måste vara en lista.");
        return n;
    }

    private static double number(JsonNode in, String field) {
        JsonNode n = in.path(field);
        if (!n.isNumber()) throw new ToolError(field + " saknas eller är inte ett tal.");
        return n.asDouble();
    }

    private static String text(JsonNode in, String field) {
        JsonNode n = in.path(field);
        return n.isMissingNode() || n.isNull() ? null : n.asText();
    }

    private ObjectNode percents(double[] fractions) {
        ObjectNode n = objectMapper.createObjectNode();
        for (int i = 0; i < 3; i++) n.put(SIGNS.get(i), round1(fractions[i] * 100));
        return n;
    }

    private String write(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static BigDecimal prob(double v) {
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP);
    }

    static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000) / 10000.0;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
