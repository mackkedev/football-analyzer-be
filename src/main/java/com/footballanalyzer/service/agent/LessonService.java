package com.footballanalyzer.service.agent;

import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.repository.*;
import com.footballanalyzer.service.agent.llm.AgentLlm;
import com.footballanalyzer.service.agent.llm.ScriptedAgentLlm;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

/**
 * The agent's memory. After a round is settled: the facts are computed in code (where the public was wrong, where
 * the agent was wrong, how the coupon covered the result), the model writes its post-mortem from them, and the
 * lessons are shown to the agent before its next analysis (tool get_lessons).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LessonService {

    private static final String[] SIGNS = {"1", "X", "2"};
    /** A sign the public gave less than this (fraction) that comes in is a skräll. */
    static final double UPSET_STRECK = 0.25;
    static final int MAX_LESSONS = 5;

    private final AgentProperties props;
    private final ObjectMapper objectMapper;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetDrawRepository drawRepository;
    private final MatchAssessmentRepository assessmentRepository;
    private final SystemPickRepository pickRepository;
    private final SystemProposalRepository proposalRepository;
    private final RoundResultRepository resultRepository;
    private final AgentLessonRepository lessonRepository;
    private final SnapshotService snapshotService;
    private final PublicBiasService publicBiasService;

    /** The lesson and, when a model wrote it, its turn (for tokens and cost). */
    public record Written(AgentLesson lesson, AgentLlm.LlmTurn turn) {}

    // ==========================================
    // Writing a post-mortem
    // ==========================================

    public Written write(AgentRun run, StryktipsetDraw draw, SystemProposal proposal, AgentLlm llm) {
        ObjectNode facts = facts(draw, proposal);
        AgentLlm.LlmTurn turn = null;
        JsonNode review;
        if (llm instanceof ScriptedAgentLlm) {
            review = ruleBasedReview(facts);
        } else {
            String previous = write(memory(draw.getId(), draw.getProduct()).path("recentLessons"));
            turn = llm.next(AgentPrompts.lessonSystem(TipsProduct.displayName(draw.getProduct())), List.of(new AgentLlm.UserText(
                    AgentPrompts.lessonInstruction(write(facts), previous))), List.of());
            review = parseReview(turn.text());
        }
        AgentLesson lesson = lessonRepository.findByDrawId(draw.getId()).orElseGet(AgentLesson::new);
        lesson.setDrawId(draw.getId());
        lesson.setProposalId(proposal.getId());
        lesson.setRunId(run.getId());
        lesson.setModel(llm.model());
        lesson.setSummary(review.path("summary").asText(""));
        lesson.setPublicMistakes(write(list(review.path("publicMistakes"), 8)));
        lesson.setOwnMistakes(write(list(review.path("ownMistakes"), 8)));
        lesson.setLessons(write(list(review.path("lessons"), MAX_LESSONS)));
        lesson.setFacts(write(facts));
        lesson.setCreatedAt(LocalDateTime.now());
        return new Written(lessonRepository.save(lesson), turn);
    }

    /** The numbers the post-mortem rests on. Uses the Friday coupon's own assessments and streck. */
    ObjectNode facts(StryktipsetDraw draw, SystemProposal proposal) {
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        List<MatchAssessment> assessments = assessmentRepository.findByRunIdOrderByEventNumberAsc(proposal.getRunId());
        List<SystemPick> picks = pickRepository.findByProposalIdOrderByEventNumberAsc(proposal.getId());
        List<StreckSnapshot> streck = proposal.getStreckCapturedAt() == null ? List.of()
                : snapshotService.batch(draw.getId(), proposal.getStreckCapturedAt());
        Optional<RoundResult> result = resultRepository.findByProposalId(proposal.getId());
        Map<Integer, Integer> spikes = parseSpikes(proposal.getSpikes());
        Map<Integer, String> excluded = parseExcluded(proposal.getExcluded());

        ObjectNode f = objectMapper.createObjectNode();
        f.put("drawNumber", draw.getDrawNumber());
        ObjectNode coupon = f.putObject("coupon");
        coupon.put("rows", proposal.getRowsCount());
        coupon.put("costKr", proposal.getCostSek());
        coupon.put("strategy", proposal.getStrategy());
        coupon.put("payoutFloorKr", proposal.getPayoutFloor());
        coupon.put("spikes", proposal.getSpikes());
        coupon.put("excluded", proposal.getExcluded());
        result.ifPresent(r -> {
            coupon.put("bestCorrect", r.getCorrect());
            coupon.put("winningsKr", r.getWinningsSek().doubleValue());
            coupon.set("rowsByCorrect", read(r.getRowsByCorrect()));
            f.put("outcomeRow", r.getOutcomeRow());
        });

        ArrayNode matches = f.putArray("matches");
        double agentLog = 0, marketLog = 0;
        int better = 0, worse = 0, upsets = 0, publicWrong = 0;
        for (StryktipsetEvent e : events) {
            int no = e.getEventNumber();
            int outcome = signIndex(e.getActualResult());
            if (outcome < 0) continue;
            ObjectNode m = matches.addObject();
            m.put("matchNo", no);
            m.put("match", e.getHomeTeam() + " – " + e.getAwayTeam());
            m.put("outcome", SIGNS[outcome]);
            if (e.getHomeGoals() != null) m.put("score", e.getHomeGoals() + "–" + e.getAwayGoals());

            Optional<StreckSnapshot> s = streck.stream().filter(x -> x.getEventNumber() == no).findFirst();
            if (s.isPresent()) {
                double[] sf = s.get().fractions();
                int fav = 0;
                for (int c = 1; c < 3; c++) if (sf[c] > sf[fav]) fav = c;
                m.put("streckOnOutcome", pct(sf[outcome]));
                m.put("publicFavourite", SIGNS[fav]);
                m.put("publicFavouriteStreck", pct(sf[fav]));
                boolean wrong = fav != outcome;
                m.put("publicWrong", wrong);
                if (wrong) publicWrong++;
                boolean upset = sf[outcome] < UPSET_STRECK;
                m.put("upset", upset);
                if (upset) upsets++;
            }
            Optional<MatchAssessment> a = assessments.stream().filter(x -> x.getEventNumber() == no).findFirst();
            if (a.isPresent()) {
                double agentP = a.get().probabilities()[outcome];
                double marketP = a.get().marketProbabilities()[outcome];
                m.put("agentOnOutcome", pct(agentP));
                m.put("marketOnOutcome", pct(marketP));
                if (a.get().getAdjustmentReason() != null) m.put("adjustmentReason", a.get().getAdjustmentReason());
                agentLog += Math.log(Math.max(agentP, 1e-4));
                marketLog += Math.log(Math.max(marketP, 1e-4));
                if (agentP > marketP + 0.005) better++;
                if (agentP < marketP - 0.005) worse++;
            }
            picks.stream().filter(p -> p.getEventNumber() == no).findFirst().ifPresent(p -> {
                int[] counts = {p.getRows1(), p.getRowsX(), p.getRows2()};
                m.put("rowsWithOutcome", counts[outcome]);
                m.put("couponSigns", p.getSigns());
            });
            if (spikes.containsKey(no)) {
                m.put("spike", SIGNS[spikes.get(no)]);
                m.put("spikeFailed", spikes.get(no) != outcome);
            }
            if (excluded.containsKey(no)) {
                m.put("excluded", excluded.get(no));
                m.put("excludedCameIn", excluded.get(no).contains(SIGNS[outcome]));
            }
        }
        f.put("upsets", upsets);
        f.put("publicFavouriteLost", publicWrong);
        ObjectNode vs = f.putObject("agentVsMarket");
        vs.put("matchesAgentCloser", better);
        vs.put("matchesMarketCloser", worse);
        vs.put("logScoreDiff", Math.round((agentLog - marketLog) * 1000) / 1000.0);
        return f;
    }

    /** Post-mortem without a model (simulated agent): plain rules over the facts. */
    JsonNode ruleBasedReview(ObjectNode facts) {
        List<String> publicMistakes = new ArrayList<>();
        List<String> ownMistakes = new ArrayList<>();
        List<String> lessons = new ArrayList<>();
        int missedEntirely = 0;
        boolean spikeFailed = false, excludedIn = false;
        for (JsonNode m : facts.path("matches")) {
            String label = "Match " + m.path("matchNo").asInt() + " (" + m.path("match").asText() + ")";
            if (m.path("publicWrong").asBoolean() && m.path("publicFavouriteStreck").asDouble() >= 50) {
                publicMistakes.add(String.format(Locale.ROOT, "%s: folket hade %.0f %% på %s, det blev %s.", label,
                        m.path("publicFavouriteStreck").asDouble(), m.path("publicFavourite").asText(), m.path("outcome").asText()));
            }
            if (m.path("spikeFailed").asBoolean()) {
                spikeFailed = true;
                ownMistakes.add(label + ": spiken på " + m.path("spike").asText() + " föll, det blev " + m.path("outcome").asText() + ".");
            }
            if (m.path("excludedCameIn").asBoolean()) {
                excludedIn = true;
                ownMistakes.add(label + ": det rödmarkerade tecknet " + m.path("outcome").asText() + " gick in.");
            }
            if (m.has("agentOnOutcome") && m.path("agentOnOutcome").asDouble() < m.path("marketOnOutcome").asDouble() - 2) {
                ownMistakes.add(String.format(Locale.ROOT, "%s: justerade %s ner till %.0f %% (marknaden %.0f %%) – det gick in.",
                        label, m.path("outcome").asText(), m.path("agentOnOutcome").asDouble(), m.path("marketOnOutcome").asDouble()));
            }
            if (m.has("rowsWithOutcome") && m.path("rowsWithOutcome").asInt() == 0) missedEntirely++;
        }
        int upsets = facts.path("upsets").asInt();
        if (upsets >= 3) lessons.add("Skrällvecka (" + upsets + " tecken under 25 % streck gick in): bredda ramen i matcher där favoriten är tydligt överstreckad.");
        if (spikeFailed) lessons.add("Spika bara tecken där både sannolikheten och värdekvoten är höga; en fallen spik nollar hela kupongen.");
        if (excludedIn) lessons.add("Var försiktig med att rödmarkera tecken med mer än 20 % chans.");
        if (missedEntirely > 0) lessons.add("Kupongen saknade utfallet helt i " + missedEntirely + " match(er) – ett för högt utdelningsgolv eller för smal ram.");
        JsonNode vs = facts.path("agentVsMarket");
        if (vs.path("logScoreDiff").asDouble() < 0) {
            lessons.add("Justeringarna från nyheter flyttade bort från utfallen den här omgången – var mer återhållsam med små nyheter.");
        } else if (vs.path("matchesAgentCloser").asInt() > 0) {
            lessons.add("Justeringarna från nyheter gick åt rätt håll – fortsätt väga in frånvaro av nyckelspelare.");
        }
        int best = facts.path("coupon").path("bestCorrect").asInt(0);
        int favLost = facts.path("publicFavouriteLost").asInt();
        String summary = String.format(Locale.ROOT, "Omgång %d: bästa rad %d rätt. %s, folkets favorit föll i %d %s.",
                facts.path("drawNumber").asInt(), best, upsets == 1 ? "En skräll" : upsets + " skrällar", favLost,
                favLost == 1 ? "match" : "matcher");
        ObjectNode out = objectMapper.createObjectNode();
        out.put("summary", summary);
        out.set("publicMistakes", objectMapper.valueToTree(publicMistakes));
        out.set("ownMistakes", objectMapper.valueToTree(ownMistakes));
        out.set("lessons", objectMapper.valueToTree(lessons.subList(0, Math.min(MAX_LESSONS, lessons.size()))));
        return out;
    }

    // ==========================================
    // Reading: what the agent sees before a new analysis
    // ==========================================

    /** Recent post-mortems (excluding this round), the agent's track record and the public's historical bias. */
    public ObjectNode memory(Long currentDrawId, String product) {
        ObjectNode out = objectMapper.createObjectNode();
        ArrayNode recent = out.putArray("recentLessons");
        int lessonsShown = 0;
        // Only this product's rounds: the example round (mock) never feeds the real agent, and vice versa
        for (AgentLesson l : lessonRepository.findTop10ByOrderByCreatedAtDesc()) {
            if (l.getDrawId().equals(currentDrawId) || lessonsShown >= props.getLessonRounds()) continue;
            Optional<StryktipsetDraw> lessonDraw = drawRepository.findById(l.getDrawId());
            if (lessonDraw.isEmpty() || !product.equals(lessonDraw.get().getProduct())) continue;
            lessonsShown++;
            ObjectNode n = recent.addObject();
            n.put("drawNumber", lessonDraw.get().getDrawNumber());
            n.put("summary", l.getSummary());
            n.set("lessons", read(l.getLessons()));
            n.set("ownMistakes", read(l.getOwnMistakes()));
            n.set("publicMistakes", read(l.getPublicMistakes()));
        }
        if (lessonsShown == 0) out.put("note", "Inga rättade omgångar än – inga egna lärdomar.");

        ObjectNode track = out.putObject("trackRecord");
        int rounds = 0, cost = 0, bestSum = 0;
        double winnings = 0;
        Set<Long> countedDraws = new HashSet<>();
        for (SystemProposal p : proposalRepository.findByKindOrderByCreatedAtDesc(AgentRun.Kind.FULL.name())) {
            // Newest Friday coupon per round only (a re-run replaces the earlier one), this product only
            if (!countedDraws.add(p.getDrawId())) continue;
            if (!drawRepository.findById(p.getDrawId()).map(d -> product.equals(d.getProduct())).orElse(false)) continue;
            Optional<RoundResult> r = resultRepository.findByProposalId(p.getId());
            if (r.isEmpty()) continue;
            rounds++;
            cost += p.getCostSek();
            winnings += r.get().getWinningsSek().doubleValue();
            bestSum += r.get().getCorrect();
        }
        track.put("settledRounds", rounds);
        track.put("costKr", cost);
        track.put("winningsKr", winnings);
        if (rounds > 0) track.put("averageBestCorrect", Math.round(bestSum * 10.0 / rounds) / 10.0);

        out.set("publicBias", objectMapper.valueToTree(publicBiasService.bias(product)));
        return out;
    }

    // ==========================================

    private JsonNode parseReview(String text) {
        if (text == null) throw new IllegalStateException("Modellen skrev ingen efteranalys.");
        int start = text.indexOf('{'), end = text.lastIndexOf('}');
        try {
            return objectMapper.readTree(start >= 0 && end > start ? text.substring(start, end + 1) : text);
        } catch (Exception e) {
            throw new IllegalStateException("Efteranalysen var inte giltig JSON.", e);
        }
    }

    private ArrayNode list(JsonNode node, int max) {
        ArrayNode out = objectMapper.createArrayNode();
        if (node.isArray()) {
            for (JsonNode n : node) {
                if (out.size() >= max) break;
                if (!n.asText("").isBlank()) out.add(n.asText());
            }
        }
        return out;
    }

    static Map<Integer, Integer> parseSpikes(String spikes) {
        Map<Integer, Integer> out = new HashMap<>();
        if (spikes == null || spikes.isBlank()) return out;
        for (String part : spikes.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length == 2) out.put(Integer.parseInt(kv[0].trim()), signIndex(kv[1]));
        }
        return out;
    }

    static Map<Integer, String> parseExcluded(String excluded) {
        Map<Integer, String> out = new HashMap<>();
        if (excluded == null || excluded.isBlank()) return out;
        for (String part : excluded.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length == 2) out.put(Integer.parseInt(kv[0].trim()), kv[1].trim().toUpperCase());
        }
        return out;
    }

    static int signIndex(String s) {
        if (s == null) return -1;
        return switch (s.trim().toUpperCase()) {
            case "1" -> 0;
            case "X" -> 1;
            case "2" -> 2;
            default -> -1;
        };
    }

    private static double pct(double fraction) {
        return Math.round(fraction * 1000) / 10.0;
    }

    private JsonNode read(String json) {
        try {
            return json == null ? objectMapper.createArrayNode() : objectMapper.readTree(json);
        } catch (Exception e) {
            return objectMapper.createArrayNode();
        }
    }

    private String write(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
