package com.footballanalyzer.service.pool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.integration.FallbackAIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient.PoolLessonsResponse;
import com.footballanalyzer.model.entity.AiPoolAnalysis;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.repository.AiPoolAnalysisRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * The AI's memory for pool draws: keeps every AI run (predictions, coupon, probabilities) as written, and turns
 * evaluated draws with their post-mortems into a context block for the next analysis.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PoolAnalysisMemory {

    /** How many evaluated draws the AI is reminded of. */
    static final int LESSON_DRAWS = 6;

    private final AiPoolAnalysisRepository analysisRepository;
    private final ObjectMapper objectMapper;

    /** One match of an AI run, with the market as it was when the AI answered. */
    public record Pick(int event, String home, String away, String league,
                       List<Double> odds, List<Double> publicPct,
                       String signs, Double confidence, List<Double> probs, String reasoning) {}

    /** Metrics of one evaluated AI run. */
    public record RunResult(String kind, String model, LocalDateTime createdAt, Integer hits, Integer total,
                            BigDecimal aiAvgProb, BigDecimal oddsAvgProb) {}

    /** A played draw with how the AI did and what it concluded. */
    public record DrawLearning(int drawNumber, LocalDateTime regCloseTime, List<RunResult> runs,
                               PoolLessonsResponse lessons) {}

    // ==========================================
    // Recording
    // ==========================================

    /**
     * Saves the AI's current picks for the draw (read from the events it just updated). Never throws: losing a
     * snapshot must not break generating the coupon.
     */
    public void record(StryktipsetDraw draw, String kind, List<StryktipsetEvent> events, String summary) {
        try {
            List<Pick> picks = events.stream().map(e -> toPick(e, kind)).filter(Objects::nonNull).toList();
            if (picks.isEmpty()) return;
            analysisRepository.save(AiPoolAnalysis.builder()
                    .draw(draw)
                    .kind(kind)
                    .model(FallbackAIClient.lastModel())
                    .summary(summary)
                    .picks(objectMapper.writeValueAsString(picks))
                    .build());
            log.info("Saved AI {} for {} #{} ({} matches)", kind, draw.getProduct(), draw.getDrawNumber(), picks.size());
        } catch (Exception e) {
            log.error("Failed to save AI {} for draw #{}", kind, draw.getDrawNumber(), e);
        }
    }

    private static Pick toPick(StryktipsetEvent e, String kind) {
        List<Double> odds = e.getOdds1() != null
                ? list(e.getOdds1(), e.getOddsX(), e.getOdds2())
                : list(e.getStartOdds1(), e.getStartOddsX(), e.getStartOdds2());
        List<Double> pub = list(e.getSf1(), e.getSfX(), e.getSf2());
        return switch (kind) {
            case AiPoolAnalysis.PREDICTIONS -> e.getAiPrediction() == null ? null
                    : new Pick(e.getEventNumber(), e.getHomeTeam(), e.getAwayTeam(), e.getLeagueName(), odds, pub,
                    e.getAiPrediction(), d(e.getAiConfidence()), null, e.getAiReasoning());
            case AiPoolAnalysis.COUPON -> e.getCouponSigns() == null ? null
                    : new Pick(e.getEventNumber(), e.getHomeTeam(), e.getAwayTeam(), e.getLeagueName(), odds, pub,
                    e.getCouponSigns(), null, null, e.getCouponReasoning());
            case AiPoolAnalysis.PROBABILITIES -> {
                List<Double> p = list(e.getAiProb1(), e.getAiProbX(), e.getAiProb2());
                yield p == null ? null
                        : new Pick(e.getEventNumber(), e.getHomeTeam(), e.getAwayTeam(), e.getLeagueName(), odds, pub,
                        SIGNS[argMax(p)], null, p, e.getAiProbReasoning());
            }
            default -> null;
        };
    }

    // ==========================================
    // Reading
    // ==========================================

    public List<Pick> picks(AiPoolAnalysis analysis) {
        try {
            return objectMapper.readValue(analysis.getPicks(), new TypeReference<List<Pick>>() {});
        } catch (Exception e) {
            log.error("Unreadable picks in ai_pool_analysis {}", analysis.getId(), e);
            return List.of();
        }
    }

    public PoolLessonsResponse lessons(StryktipsetDraw draw) {
        if (draw.getAiLessons() == null) return null;
        try {
            return objectMapper.readValue(draw.getAiLessons(), PoolLessonsResponse.class);
        } catch (Exception e) {
            log.error("Unreadable lessons on draw #{}", draw.getDrawNumber(), e);
            return null;
        }
    }

    /**
     * The runs that count for a draw: per kind the latest one made before the deadline (what would have been
     * played), or the latest at all when every run came after it.
     */
    public static List<AiPoolAnalysis> playedRuns(StryktipsetDraw draw, List<AiPoolAnalysis> runs) {
        Map<String, AiPoolAnalysis> byKind = new LinkedHashMap<>();
        for (AiPoolAnalysis a : runs) { // oldest first
            AiPoolAnalysis current = byKind.get(a.getKind());
            boolean beforeClose = !a.getCreatedAt().isAfter(draw.getRegCloseTime());
            boolean currentBeforeClose = current != null && !current.getCreatedAt().isAfter(draw.getRegCloseTime());
            if (current == null || beforeClose || !currentBeforeClose) byKind.put(a.getKind(), a);
        }
        return new ArrayList<>(byKind.values());
    }

    /** Recent evaluated draws, most recent first, for the UI and the prompt. */
    public List<DrawLearning> recentLearnings(String product, int limit) {
        List<DrawLearning> out = new ArrayList<>();
        for (StryktipsetDraw draw : analysisRepository.findDrawsWithLessons(product, PageRequest.of(0, limit))) {
            List<RunResult> runs = playedRuns(draw, analysisRepository.findByDrawIdOrderByCreatedAtAsc(draw.getId()))
                    .stream()
                    .filter(a -> a.getEvaluatedAt() != null)
                    .map(a -> new RunResult(a.getKind(), a.getModel(), a.getCreatedAt(), a.getHits(), a.getTotal(),
                            a.getAiAvgProb(), a.getOddsAvgProb()))
                    .toList();
            out.add(new DrawLearning(draw.getDrawNumber(), draw.getRegCloseTime(), runs, lessons(draw)));
        }
        return out;
    }

    /**
     * Context block appended to predictions, coupon and probability requests. Empty until at least one draw has
     * been played and reviewed.
     */
    public String lessonsContext(String product) {
        List<DrawLearning> learnings;
        try {
            learnings = recentLearnings(product, LESSON_DRAWS);
        } catch (Exception e) {
            log.error("Could not load AI lessons for {}", product, e);
            return "";
        }
        if (learnings.isEmpty()) return "";

        StringBuilder sb = new StringBuilder("\n=== LÄRDOMAR FRÅN DINA TIDIGARE OMGÅNGAR ===\n");
        sb.append("Nedan är din egen genomgång av tidigare omgångar jämförd med facit. Använd lärdomarna där de ")
                .append("passar, men varje omgång är ny och ").append(learnings.size())
                .append(" omgångar är ett litet underlag — låt dem justera, inte styra, din analys.\n\n");
        sb.append(totals(learnings)).append("\n\n");

        for (DrawLearning l : learnings) {
            sb.append("Omgång ").append(l.drawNumber());
            if (l.regCloseTime() != null) sb.append(" (").append(l.regCloseTime().toLocalDate()).append(")");
            sb.append(": ").append(runsText(l.runs())).append('\n');
            PoolLessonsResponse lessons = l.lessons();
            if (lessons != null) {
                if (lessons.getSummary() != null) sb.append("  Sammanfattning: ").append(lessons.getSummary()).append('\n');
                if (lessons.getLessons() != null && !lessons.getLessons().isEmpty()) {
                    sb.append("  Lärdomar:\n");
                    lessons.getLessons().forEach(x -> sb.append("  - ").append(x).append('\n'));
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String totals(List<DrawLearning> learnings) {
        List<String> parts = new ArrayList<>();
        DoubleSummaryStatistics pred = stats(learnings, AiPoolAnalysis.PREDICTIONS);
        if (pred.getCount() > 0) parts.add(String.format(Locale.ROOT, "tips %.1f/13 rätt i snitt", pred.getAverage()));
        DoubleSummaryStatistics coupon = stats(learnings, AiPoolAnalysis.COUPON);
        if (coupon.getCount() > 0) {
            parts.add(String.format(Locale.ROOT, "kupongen %.1f rätt i snitt (bästa %.0f)",
                    coupon.getAverage(), coupon.getMax()));
        }
        List<RunResult> probs = learnings.stream().flatMap(l -> l.runs().stream())
                .filter(r -> AiPoolAnalysis.PROBABILITIES.equals(r.kind()) && r.aiAvgProb() != null && r.oddsAvgProb() != null)
                .toList();
        if (!probs.isEmpty()) {
            double ai = probs.stream().mapToDouble(r -> r.aiAvgProb().doubleValue()).average().orElse(0);
            double odds = probs.stream().mapToDouble(r -> r.oddsAvgProb().doubleValue()).average().orElse(0);
            parts.add(String.format(Locale.ROOT, "dina sannolikheter gav rätt utfall %.0f %% i snitt mot oddsens %.0f %% (%s)",
                    ai * 100, odds * 100, ai > odds ? "du slog oddsen" : "oddsen var bättre"));
        }
        return "Totalt senaste " + learnings.size() + " omgångarna: "
                + (parts.isEmpty() ? "inga mätvärden" : String.join(", ", parts)) + ".";
    }

    private static DoubleSummaryStatistics stats(List<DrawLearning> learnings, String kind) {
        return learnings.stream().flatMap(l -> l.runs().stream())
                .filter(r -> kind.equals(r.kind()) && r.hits() != null)
                .mapToDouble(RunResult::hits)
                .summaryStatistics();
    }

    static String runsText(List<RunResult> runs) {
        List<String> parts = new ArrayList<>();
        for (RunResult r : runs) {
            if (r.hits() == null) continue;
            switch (r.kind()) {
                case AiPoolAnalysis.PREDICTIONS -> parts.add("tips " + r.hits() + "/" + r.total() + " rätt");
                case AiPoolAnalysis.COUPON -> parts.add("kupong " + r.hits() + " rätt");
                case AiPoolAnalysis.PROBABILITIES -> parts.add(r.aiAvgProb() == null ? "sannolikheter"
                        : String.format(Locale.ROOT, "sannolikheter %.0f %% på rätt utfall (oddsen %.0f %%)",
                        r.aiAvgProb().doubleValue() * 100, r.oddsAvgProb().doubleValue() * 100));
                default -> { }
            }
        }
        return parts.isEmpty() ? "ej utvärderad" : String.join(", ", parts);
    }

    // ==========================================
    // Helpers
    // ==========================================

    static final String[] SIGNS = {"1", "X", "2"};

    static int signIndex(String sign) {
        return switch (sign) {
            case "1" -> 0;
            case "X" -> 1;
            case "2" -> 2;
            default -> -1;
        };
    }

    static int argMax(List<Double> p) {
        int best = 0;
        for (int i = 1; i < p.size(); i++) if (p.get(i) > p.get(best)) best = i;
        return best;
    }

    /** Margin-free probabilities from decimal odds, or null when odds are missing. */
    static double[] impliedFromOdds(List<Double> odds) {
        if (odds == null || odds.size() != 3 || odds.stream().anyMatch(o -> o == null || o <= 0)) return null;
        double[] inv = {1 / odds.get(0), 1 / odds.get(1), 1 / odds.get(2)};
        double sum = inv[0] + inv[1] + inv[2];
        return new double[]{inv[0] / sum, inv[1] / sum, inv[2] / sum};
    }

    private static Double d(BigDecimal v) {
        return v == null ? null : v.doubleValue();
    }

    private static List<Double> list(BigDecimal a, BigDecimal b, BigDecimal c) {
        if (a == null || b == null || c == null) return null;
        return List.of(a.doubleValue(), b.doubleValue(), c.doubleValue());
    }
}
