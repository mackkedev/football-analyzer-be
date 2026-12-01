package com.footballanalyzer.service.pool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.integration.claude.AIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient.PoolLessonsResponse;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.AiPoolAnalysis;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.repository.AiPoolAnalysisRepository;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.service.StryktipsetService;
import com.footballanalyzer.service.pool.PoolAnalysisMemory.Pick;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Closes the loop on pool analyses: once a draw is played, scores every saved AI run against the result and
 * asks the AI for a post-mortem of its own picks. {@link PoolAnalysisMemory} feeds both into later analyses.
 *
 * Not transactional on purpose: the post-mortem is an AI call and should not hold a DB connection.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PoolLearningService {

    /** Max characters of the AI's old reasoning per match in the post-mortem prompt. */
    private static final int REASONING_CHARS = 280;

    private final AiPoolAnalysisRepository analysisRepository;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetService stryktipsetService;
    private final PoolAnalysisMemory memory;
    private final AIClient aiClient;
    private final ObjectMapper objectMapper;

    public record LearnResult(String product, int runsEvaluated, int postMortemsWritten,
                              List<Integer> waitingForResult, List<String> errors) {}

    /** Evaluates every closed draw with AI runs that hasn't been learned from yet. */
    public LearnResult learn(String product) {
        int evaluated = 0, postMortems = 0;
        List<Integer> waiting = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        List<StryktipsetDraw> draws = new ArrayList<>(
                analysisRepository.findDrawsToLearnFrom(product, LocalDateTime.now()));
        draws.sort(Comparator.comparing(StryktipsetDraw::getDrawNumber));

        for (StryktipsetDraw draw : draws) {
            List<StryktipsetEvent> events = resultEvents(product, draw);
            if (events == null) {
                waiting.add(draw.getDrawNumber());
                continue;
            }
            Map<Integer, String> actual = new HashMap<>();
            events.forEach(e -> actual.put(e.getEventNumber(), e.getActualResult()));

            List<AiPoolAnalysis> runs = analysisRepository.findByDrawIdOrderByCreatedAtAsc(draw.getId());
            for (AiPoolAnalysis run : runs) {
                if (run.getEvaluatedAt() != null) continue;
                score(run, actual);
                analysisRepository.save(run);
                evaluated++;
            }

            if (draw.getAiLessons() == null) {
                try {
                    if (writePostMortem(draw, runs, events)) postMortems++;
                } catch (Exception e) {
                    // Retried on the next run; the scores are already saved
                    log.error("Post-mortem failed for {} #{}", product, draw.getDrawNumber(), e);
                    errors.add("#" + draw.getDrawNumber() + ": " + e.getMessage());
                }
            }
        }

        log.info("Pool learning {}: {} runs evaluated, {} post-mortems, waiting for result: {}",
                product, evaluated, postMortems, waiting);
        return new LearnResult(product, evaluated, postMortems, waiting, errors);
    }

    /** The draw's events once all 13 have a result (fetching it from Svenska Spel if needed), else null. */
    private List<StryktipsetEvent> resultEvents(String product, StryktipsetDraw draw) {
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (complete(events)) return events;
        try {
            stryktipsetService.syncHistoricalDraw(product, draw.getDrawNumber());
        } catch (Exception e) {
            log.warn("Could not fetch the result of {} #{}: {}", product, draw.getDrawNumber(), e.getMessage());
            return null;
        }
        events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        return complete(events) ? events : null;
    }

    private static boolean complete(List<StryktipsetEvent> events) {
        return events.size() == 13 && events.stream().allMatch(e -> e.getActualResult() != null
                && PoolAnalysisMemory.signIndex(e.getActualResult()) >= 0);
    }

    /** hits = matches where the AI's sign(s) held the result (for a coupon: the best row's number of rätt). */
    void score(AiPoolAnalysis run, Map<Integer, String> actual) {
        int hits = 0, total = 0;
        double aiSum = 0, oddsSum = 0;
        int probCount = 0;
        for (Pick p : memory.picks(run)) {
            String result = actual.get(p.event());
            if (result == null) continue;
            total++;
            if (p.signs() != null && Arrays.asList(p.signs().split(",")).contains(result)) hits++;
            if (p.probs() != null) {
                double[] implied = PoolAnalysisMemory.impliedFromOdds(p.odds());
                if (implied != null) {
                    int idx = PoolAnalysisMemory.signIndex(result);
                    aiSum += p.probs().get(idx);
                    oddsSum += implied[idx];
                    probCount++;
                }
            }
        }
        run.setHits(hits);
        run.setTotal(total);
        if (probCount > 0) {
            run.setAiAvgProb(BigDecimal.valueOf(aiSum / probCount).setScale(4, RoundingMode.HALF_UP));
            run.setOddsAvgProb(BigDecimal.valueOf(oddsSum / probCount).setScale(4, RoundingMode.HALF_UP));
        }
        run.setEvaluatedAt(LocalDateTime.now());
    }

    private boolean writePostMortem(StryktipsetDraw draw, List<AiPoolAnalysis> runs, List<StryktipsetEvent> events)
            throws Exception {
        List<AiPoolAnalysis> played = PoolAnalysisMemory.playedRuns(draw, runs);
        if (played.isEmpty()) return false;

        PoolLessonsResponse lessons = aiClient.reviewPoolOutcome(outcomeContext(draw, played, events));
        if (lessons == null) {
            throw new IllegalStateException("AI:n gav ingen genomgång");
        }
        // Re-read: syncing the result may have changed the draw since it was loaded
        StryktipsetDraw fresh = drawRepository.findById(draw.getId()).orElseThrow();
        fresh.setAiLessons(objectMapper.writeValueAsString(lessons));
        fresh.setAiLessonsAt(LocalDateTime.now());
        drawRepository.save(fresh);
        log.info("Post-mortem saved for {} #{}: {}", draw.getProduct(), draw.getDrawNumber(), lessons.getSummary());
        return true;
    }

    /** Per match: market, what the AI said (per kind) and the result. */
    String outcomeContext(StryktipsetDraw draw, List<AiPoolAnalysis> played, List<StryktipsetEvent> events) {
        Map<String, Map<Integer, Pick>> byKind = new LinkedHashMap<>();
        for (AiPoolAnalysis run : played) {
            Map<Integer, Pick> picks = new HashMap<>();
            memory.picks(run).forEach(p -> picks.put(p.event(), p));
            byKind.put(run.getKind(), picks);
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%s omgång %d (spelstopp %s) — facit är klart.%n%n",
                TipsProduct.displayName(draw.getProduct()), draw.getDrawNumber(), draw.getRegCloseTime()));

        for (StryktipsetEvent e : events) {
            sb.append(String.format("Match %d: %s – %s%s%n", e.getEventNumber(), e.getHomeTeam(), e.getAwayTeam(),
                    e.getLeagueName() != null ? " (" + e.getLeagueName() + ")" : ""));
            Pick any = byKind.values().stream().map(m -> m.get(e.getEventNumber()))
                    .filter(Objects::nonNull).findFirst().orElse(null);
            if (any != null) {
                double[] implied = PoolAnalysisMemory.impliedFromOdds(any.odds());
                if (implied != null) {
                    sb.append(String.format(Locale.ROOT, "  Oddsens sannolikhet 1/X/2: %.0f/%.0f/%.0f %%%n",
                            implied[0] * 100, implied[1] * 100, implied[2] * 100));
                }
                if (any.publicPct() != null) {
                    sb.append(String.format(Locale.ROOT, "  Svenska Folket 1/X/2: %.0f/%.0f/%.0f %%%n",
                            any.publicPct().get(0), any.publicPct().get(1), any.publicPct().get(2)));
                }
            }
            for (Map.Entry<String, Map<Integer, Pick>> kind : byKind.entrySet()) {
                Pick p = kind.getValue().get(e.getEventNumber());
                if (p == null) continue;
                sb.append("  ").append(label(kind.getKey())).append(": ").append(p.signs());
                if (p.confidence() != null) sb.append(String.format(Locale.ROOT, " (säkerhet %.2f)", p.confidence()));
                if (p.probs() != null) {
                    sb.append(String.format(Locale.ROOT, " (%.0f/%.0f/%.0f %%)",
                            p.probs().get(0) * 100, p.probs().get(1) * 100, p.probs().get(2) * 100));
                }
                if (p.reasoning() != null && !p.reasoning().isBlank()) {
                    sb.append(" — ").append(shorten(p.reasoning()));
                }
                sb.append('\n');
            }
            sb.append("  RESULTAT: ").append(e.getActualResult());
            if (e.getHomeGoals() != null) sb.append(" (").append(e.getHomeGoals()).append("-").append(e.getAwayGoals()).append(")");
            sb.append("\n\n");
        }

        sb.append("Utfall: ").append(PoolAnalysisMemory.runsText(played.stream()
                .map(a -> new PoolAnalysisMemory.RunResult(a.getKind(), a.getModel(), a.getCreatedAt(), a.getHits(),
                        a.getTotal(), a.getAiAvgProb(), a.getOddsAvgProb()))
                .toList())).append('\n');
        played.stream().filter(a -> a.getSummary() != null && !a.getSummary().isBlank())
                .forEach(a -> sb.append("Din strategi (").append(label(a.getKind())).append("): ")
                        .append(shorten(a.getSummary())).append('\n'));
        return sb.toString();
    }

    private static String label(String kind) {
        return switch (kind) {
            case AiPoolAnalysis.PREDICTIONS -> "Ditt tips";
            case AiPoolAnalysis.COUPON -> "Din kupong";
            case AiPoolAnalysis.PROBABILITIES -> "Dina sannolikheter";
            default -> kind;
        };
    }

    private static String shorten(String text) {
        String t = text.replaceAll("\\s+", " ").trim();
        return t.length() <= REASONING_CHARS ? t : t.substring(0, REASONING_CHARS) + "…";
    }
}
