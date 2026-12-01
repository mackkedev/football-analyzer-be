package com.footballanalyzer.service;

import com.footballanalyzer.integration.claude.ClaudeAIClient;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.service.rowvalue.RowSelectionService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CouponSpikesTest {

    // Home favourites of decreasing strength: match 1 is the clearest, match 13 the tightest
    private static List<StryktipsetEvent> events() {
        List<StryktipsetEvent> list = new ArrayList<>();
        for (int i = 1; i <= 13; i++) {
            double home = 1.20 + i * 0.12;
            list.add(StryktipsetEvent.builder()
                    .eventNumber(i).homeTeam("H" + i).awayTeam("A" + i)
                    .odds1(BigDecimal.valueOf(home)).oddsX(BigDecimal.valueOf(4.0)).odds2(BigDecimal.valueOf(6.0))
                    .sf1(BigDecimal.valueOf(60)).sfX(BigDecimal.valueOf(25)).sf2(BigDecimal.valueOf(15))
                    .build());
        }
        return list;
    }

    private static ClaudeAIClient.StryktipsetCouponPick pick(int event, String... signs) {
        ClaudeAIClient.StryktipsetCouponPick p = new ClaudeAIClient.StryktipsetCouponPick();
        p.setEventNumber(event);
        p.setSigns(List.of(signs));
        p.setReasoning("AI " + event);
        return p;
    }

    /** AI coupon: matches 1-6 singles on 1, matches 7-13 halvgarderingar 1,X. */
    private static Map<Integer, ClaudeAIClient.StryktipsetCouponPick> aiCoupon() {
        Map<Integer, ClaudeAIClient.StryktipsetCouponPick> picks = new HashMap<>();
        for (int i = 1; i <= 6; i++) picks.put(i, pick(i, "1"));
        for (int i = 7; i <= 13; i++) picks.put(i, pick(i, "1", "X"));
        return picks;
    }

    private static void assertShape(List<StryktipsetService.CouponLine> lines) {
        assertEquals(13, lines.size());
        assertEquals(7, lines.stream().filter(l -> l.signs.size() == 2).count(), "7 halvgarderingar");
        assertEquals(6, lines.stream().filter(l -> l.signs.size() == 1).count(), "6 singles");
    }

    @Test
    void spikeOnAiHalvgarderingIsForcedAndAnotherSingleBecomesHalv() {
        // Spike match 10 (an AI halvgardering) on 2, and match 2 (an AI single on 1) on X
        int[] spikes = RowSelectionService.parseSpikes("-X-------2---");
        List<StryktipsetService.CouponLine> lines = StryktipsetService.enforceSpikes(events(), aiCoupon(), spikes);

        assertShape(lines);
        assertEquals(List.of("X"), lines.get(1).signs);
        assertEquals(List.of("2"), lines.get(9).signs);
        assertTrue(lines.get(9).reasoning.startsWith("Spik vald av användaren: 2."));
        // Match 10 lost its halvgardering → the least certain free single (match 6) is widened
        assertEquals(2, lines.get(5).signs.size());
        assertEquals(List.of("1"), lines.get(0).signs, "the clearest single is untouched");
    }

    @Test
    void sixSpikesFillAllSinglesAndOtherSevenAreHalvs() {
        int[] spikes = RowSelectionService.parseSpikes("-------111111");
        List<StryktipsetService.CouponLine> lines = StryktipsetService.enforceSpikes(events(), aiCoupon(), spikes);

        assertShape(lines);
        for (int m = 0; m < 7; m++) assertEquals(2, lines.get(m).signs.size(), "match " + (m + 1));
        for (int m = 7; m < 13; m++) assertEquals(List.of("1"), lines.get(m).signs, "match " + (m + 1));
    }

    @Test
    void missingAiPickFallsBackToMostLikelySign() {
        Map<Integer, ClaudeAIClient.StryktipsetCouponPick> picks = aiCoupon();
        picks.remove(3);
        List<StryktipsetService.CouponLine> lines =
                StryktipsetService.enforceSpikes(events(), picks, RowSelectionService.parseSpikes("X------------"));
        assertShape(lines);
        assertEquals(List.of("X"), lines.get(0).signs);
    }
}
