package com.footballanalyzer.service.rowvalue;

import com.footballanalyzer.integration.claude.AIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient.MatchProbability;
import com.footballanalyzer.integration.claude.ClaudeAIClient.StryktipsetProbabilitiesResponse;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.AiPoolAnalysis;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Asks the AI (Gemini with Google Search) for its own 1/X/2 probabilities for the current draw's
 * 13 matches and stores them. {@link RowSelectionService} blends them with the odds.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiProbabilityService {

    private final AIClient aiClient;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final com.footballanalyzer.service.pool.PoolAnalysisMemory poolMemory;

    /**
     * @param matchesChanged matches where the AI moved some sign at least {@link #CHANGED_THRESHOLD} from the odds —
     *                       0 means the analysis added nothing over the odds
     * @param model          which model answered (Gemini, or Claude as fallback)
     */
    public record AiProbabilityResult(String product, int drawNumber, int matchesUpdated,
                                      List<Integer> matchesMissing, int sources,
                                      int matchesChanged, String model, Integer searches,
                                      int valuePicks, String bigWinPlan) {}

    /** A move of 2 percentage points on any sign counts as the AI changing the match. */
    static final double CHANGED_THRESHOLD = 0.02;

    /**
     * Not transactional on purpose: the grounded AI call can take a minute and should not hold a DB connection.
     */
    public AiProbabilityResult estimate(String product) {
        StryktipsetDraw draw = drawRepository.findCurrent(product)
                .orElseThrow(() -> new IllegalArgumentException("No " + TipsProduct.displayName(product)
                        + " draw available. Sync it first."));
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (events.size() != RowValueCalculator.MATCHES) {
            throw new IllegalArgumentException("Draw #" + draw.getDrawNumber() + " has " + events.size() + " events");
        }

        StryktipsetProbabilitiesResponse response = aiClient.estimateStryktipsetProbabilities(buildContext(draw, events));
        if (response == null || response.getMatches() == null) {
            throw new IllegalStateException("AI returned no probabilities — check the backend log");
        }

        int updated = 0, changed = 0, valuePicks = 0;
        List<Integer> missing = new java.util.ArrayList<>();
        for (StryktipsetEvent event : events) {
            MatchProbability mp = response.getMatches().stream()
                    .filter(m -> event.getEventNumber().equals(m.getEventNumber()))
                    .findFirst().orElse(null);
            double[] p = mp == null ? null : normalised(mp.getP1(), mp.getPx(), mp.getP2());
            if (p == null) {
                missing.add(event.getEventNumber());
                continue;
            }
            event.setAiProb1(bd(p[0]));
            event.setAiProbX(bd(p[1]));
            event.setAiProb2(bd(p[2]));
            event.setAiProbReasoning(mp.getReasoning());
            event.setAiProbFactors(mp.getKeyFactors() == null ? null : String.join("\n", mp.getKeyFactors()));
            String valueSigns = valueSigns(mp.getValueSigns());
            event.setAiValueSigns(valueSigns);
            event.setAiValueNote(mp.getValueNote());
            eventRepository.save(event);
            updated++;
            if (!valueSigns.isEmpty()) valuePicks++;
            double[] odds = oddsProbabilities(event);
            if (odds != null && maxDiff(p, odds) >= CHANGED_THRESHOLD) changed++;
        }

        String model = com.footballanalyzer.integration.FallbackAIClient.lastModel();
        List<String> sources = response.getSources() == null ? List.of() : response.getSources();
        draw.setAiProbSources(String.join("\n", sources));
        draw.setAiProbUpdatedAt(LocalDateTime.now());
        draw.setAiProbModel(model);
        draw.setAiProbSearches(response.getSearches());
        draw.setAiBigWinPlan(response.getBigWinPlan());
        drawRepository.save(draw);
        poolMemory.record(draw, AiPoolAnalysis.PROBABILITIES, events, response.getBigWinPlan());

        log.info("AI probabilities for {} #{} by {}: updated={} changed={} valuePicks={} missing={} searches={} sources={}",
                product, draw.getDrawNumber(), model, updated, changed, valuePicks, missing,
                response.getSearches(), sources.size());
        return new AiProbabilityResult(product, draw.getDrawNumber(), updated, missing, sources.size(),
                changed, model, response.getSearches(), valuePicks, response.getBigWinPlan());
    }

    /** "1", "X", "2" in that order, at most two, comma separated; "" when the AI saw no value. */
    static String valueSigns(List<String> raw) {
        if (raw == null) return "";
        List<String> signs = java.util.stream.Stream.of("1", "X", "2")
                .filter(s -> raw.stream().anyMatch(r -> r != null && s.equalsIgnoreCase(r.trim())))
                .toList();
        return signs.size() > 2 ? "" : String.join(",", signs);
    }

    private static double[] oddsProbabilities(StryktipsetEvent e) {
        BigDecimal o1 = e.getOdds1() != null ? e.getOdds1() : e.getStartOdds1();
        BigDecimal oX = e.getOdds1() != null ? e.getOddsX() : e.getStartOddsX();
        BigDecimal o2 = e.getOdds1() != null ? e.getOdds2() : e.getStartOdds2();
        if (o1 == null || oX == null || o2 == null) return null;
        return RowValueCalculator.probabilitiesFromOdds(new double[][]{
                {o1.doubleValue(), oX.doubleValue(), o2.doubleValue()}})[0];
    }

    private static double maxDiff(double[] a, double[] b) {
        double max = 0;
        for (int i = 0; i < 3; i++) max = Math.max(max, Math.abs(a[i] - b[i]));
        return max;
    }

    private String buildContext(StryktipsetDraw draw, List<StryktipsetEvent> events) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%s omgång %d — spelstopp %s. Dagens datum: %s.%n%n",
                TipsProduct.displayName(draw.getProduct()), draw.getDrawNumber(), draw.getRegCloseTime(),
                java.time.LocalDate.now()));
        for (StryktipsetEvent e : events) {
            sb.append(String.format("Match %d: %s vs %s%n", e.getEventNumber(), e.getHomeTeam(), e.getAwayTeam()));
            sb.append(String.format("  Liga: %s, avspark: %s%n",
                    e.getLeagueName() != null ? e.getLeagueName() : "okänd", e.getKickoffTime()));
            BigDecimal o1 = e.getOdds1() != null ? e.getOdds1() : e.getStartOdds1();
            BigDecimal oX = e.getOdds1() != null ? e.getOddsX() : e.getStartOddsX();
            BigDecimal o2 = e.getOdds1() != null ? e.getOdds2() : e.getStartOdds2();
            if (o1 != null && oX != null && o2 != null) {
                double[] p = RowValueCalculator.probabilitiesFromOdds(new double[][]{
                        {o1.doubleValue(), oX.doubleValue(), o2.doubleValue()}})[0];
                sb.append(String.format("  Odds: 1=%.2f X=%.2f 2=%.2f  →  implied p1=%.3f px=%.3f p2=%.3f%n",
                        o1, oX, o2, p[0], p[1], p[2]));
            }
            if (e.getSf1() != null) {
                sb.append(String.format("  Svenska Folket: 1=%.0f%% X=%.0f%% 2=%.0f%%%n", e.getSf1(), e.getSfX(), e.getSf2()));
            }
            sb.append('\n');
        }
        sb.append(poolMemory.lessonsContext(draw.getProduct()));
        return sb.toString();
    }

    /** Validates and normalises an AI probability triple; null if unusable. */
    static double[] normalised(Double p1, Double px, Double p2) {
        if (p1 == null || px == null || p2 == null) return null;
        if (p1 < 0 || px < 0 || p2 < 0) return null;
        double sum = p1 + px + p2;
        if (sum < 0.9 || sum > 1.1) return null; // clearly not probabilities
        return new double[]{p1 / sum, px / sum, p2 / sum};
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP);
    }
}
