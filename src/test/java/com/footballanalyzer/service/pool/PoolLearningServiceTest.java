package com.footballanalyzer.service.pool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.model.entity.AiPoolAnalysis;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.service.pool.PoolAnalysisMemory.Pick;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PoolLearningServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final PoolAnalysisMemory memory = new PoolAnalysisMemory(null, mapper);
    private final PoolLearningService service =
            new PoolLearningService(null, null, null, null, memory, null, mapper);

    private static final List<Double> EVEN_ODDS = List.of(3.0, 3.0, 3.0); // 1/3 each, margin-free

    private AiPoolAnalysis run(String kind, List<Pick> picks) throws Exception {
        return AiPoolAnalysis.builder().kind(kind).picks(mapper.writeValueAsString(picks)).build();
    }

    @Test
    void couponHitsCountMatchesWhoseSignsHoldTheResult() throws Exception {
        AiPoolAnalysis coupon = run(AiPoolAnalysis.COUPON, List.of(
                new Pick(1, "A", "B", null, EVEN_ODDS, null, "1,X", null, null, null),   // X → hit
                new Pick(2, "C", "D", null, EVEN_ODDS, null, "2", null, null, null),     // 1 → miss
                new Pick(3, "E", "F", null, EVEN_ODDS, null, "X,2", null, null, null))); // 2 → hit

        service.score(coupon, Map.of(1, "X", 2, "1", 3, "2"));

        assertEquals(2, coupon.getHits());
        assertEquals(3, coupon.getTotal());
        assertNull(coupon.getAiAvgProb());
        assertNotNull(coupon.getEvaluatedAt());
    }

    @Test
    void probabilitiesAreComparedWithTheOdds() throws Exception {
        AiPoolAnalysis probs = run(AiPoolAnalysis.PROBABILITIES, List.of(
                new Pick(1, "A", "B", null, EVEN_ODDS, null, "1", null, List.of(0.6, 0.2, 0.2), null),
                new Pick(2, "C", "D", null, EVEN_ODDS, null, "2", null, List.of(0.2, 0.2, 0.6), null)));

        service.score(probs, Map.of(1, "1", 2, "X"));

        assertEquals(1, probs.getHits()); // top sign right in match 1 only
        assertEquals(0.4, probs.getAiAvgProb().doubleValue(), 1e-4);   // (0.6 + 0.2) / 2
        assertEquals(1.0 / 3, probs.getOddsAvgProb().doubleValue(), 1e-4);
    }

    @Test
    void playedRunIsTheLatestBeforeTheDeadline() {
        LocalDateTime close = LocalDateTime.of(2026, 11, 14, 15, 59);
        StryktipsetDraw draw = StryktipsetDraw.builder().regCloseTime(close).build();
        AiPoolAnalysis early = AiPoolAnalysis.builder().id(1L).kind(AiPoolAnalysis.COUPON).createdAt(close.minusDays(2)).build();
        AiPoolAnalysis late = AiPoolAnalysis.builder().id(2L).kind(AiPoolAnalysis.COUPON).createdAt(close.minusHours(1)).build();
        AiPoolAnalysis after = AiPoolAnalysis.builder().id(3L).kind(AiPoolAnalysis.COUPON).createdAt(close.plusHours(3)).build();
        AiPoolAnalysis onlyAfter = AiPoolAnalysis.builder().id(4L).kind(AiPoolAnalysis.PROBABILITIES).createdAt(close.plusHours(1)).build();

        List<AiPoolAnalysis> played = PoolAnalysisMemory.playedRuns(draw, List.of(early, late, onlyAfter, after));

        assertEquals(List.of(2L, 4L), played.stream().map(AiPoolAnalysis::getId).toList());
    }
}
