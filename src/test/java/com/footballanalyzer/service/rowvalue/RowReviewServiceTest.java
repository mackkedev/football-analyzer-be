package com.footballanalyzer.service.rowvalue;

import com.footballanalyzer.integration.claude.ClaudeAIClient.RowReviewSuggestion;
import com.footballanalyzer.service.rowvalue.RowSelectionService.MatchValue;
import com.footballanalyzer.service.rowvalue.RowSelectionService.RowSelection;
import com.footballanalyzer.service.rowvalue.RowSelectionService.RowSuggestion;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RowReviewServiceTest {

    private static RowSelection selection() {
        List<MatchValue> matches = new ArrayList<>();
        for (int m = 1; m <= 13; m++) {
            double[] p = {0.5, 0.3, 0.2};
            matches.add(new MatchValue(m, "Home" + m, "Away" + m, p, p, m == 4,
                    p, m == 4 ? new double[]{0.4, 0.35, 0.25} : null, new double[]{0.7, 0.2, 0.1},
                    new double[]{0.71, 1.5, 2.0}, new int[]{90, 8, 2},
                    m == 4 ? "Hemmalaget saknar två mittbackar." : null,
                    m == 4 ? List.of("Avstängningar hemma") : List.of(),
                    m == 4 ? List.of("X") : List.of(), m == 4 ? "Kryss understreckat." : null));
        }
        List<RowSuggestion> rows = List.of(
                new RowSuggestion("1111111111111", 1e-4, 1e-4, 450_000),
                new RowSuggestion("1X11111111112", 2e-5, 2e-5, 3_200_000));
        // timesInSelection above is counted over 100 rows; two of them are listed as examples
        return new RowSelection("stryktipset", 4980, "Open", null, 100, 100, 400_000,
                26_000_000, "median", 900_000L, 0.37, "current", 0.25, null, List.of(),
                1.2e-4, 450_000, 3_200_000, matches, rows, List.of(), 0, null, 400_000,
                "X------------", 1, 0.3, "-;-;-;40,35,25;-;-;-;-;-;-;-;-;-", 1, 1.1e-4, null, null, null,
                "likely", 0, 0, 0, "-;-;-;-;2;-;-;-;-;-;-;-;-", 1, 0.8);
    }

    @Test
    void contextContainsCoverageResearchSpikesAndPayoutProfile() {
        String ctx = RowReviewService.buildContext(selection());
        assertTrue(ctx.contains("Match 4: Home4 – Away4"));
        assertTrue(ctx.contains("Spelvärde för storvinst (AI-analysen): X — Kryss understreckat."));
        assertTrue(ctx.contains("Andel av raderna: 1=90 %  X=8 %  2=2 %"));
        assertTrue(ctx.contains("Hemmalaget saknar två mittbackar."));
        assertTrue(ctx.contains("ANVÄNDARENS %"));
        assertTrue(ctx.contains("SPIK: X"));
        assertTrue(ctx.contains("RÖDMARKERAT (användaren tror inte på, finns inte i någon rad): 2"));
        assertTrue(ctx.contains("Utdelningsprofil"));
        assertTrue(ctx.contains("1X11111111112"));
    }

    private static RowReviewSuggestion suggestion(String type, Integer event, String sign, List<Double> p, Long value) {
        RowReviewSuggestion s = new RowReviewSuggestion();
        s.setType(type);
        s.setEventNumber(event);
        s.setSign(sign);
        s.setProbabilities(p);
        s.setValue(value);
        return s;
    }

    @Test
    void sanitiseKeepsValidSuggestionsAndNormalises() {
        RowReviewSuggestion p = RowReviewService.sanitise(
                suggestion("set_probabilities", 4, null, List.of(45.0, 33.0, 23.0), null), "X------------");
        assertEquals("SET_PROBABILITIES", p.getType());
        assertEquals(100.0, p.getProbabilities().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
        assertEquals("Sätt 44/33/23 i match 4", p.getLabel());

        RowReviewSuggestion remove = RowReviewService.sanitise(suggestion("REMOVE_SPIKE", 1, null, null, null), "X------------");
        assertEquals("REMOVE_SPIKE", remove.getType());
        assertEquals("X", remove.getSign());

        assertEquals("ADD_SPIKE", RowReviewService.sanitise(suggestion("ADD_SPIKE", 2, "x", null, null), "X------------").getType());
    }

    @Test
    void sanitiseTurnsUnusableSuggestionsIntoNone() {
        String spikes = "X------------";
        assertEquals("NONE", RowReviewService.sanitise(null, spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("DELETE_ALL", 1, null, null, null), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("SET_PROBABILITIES", 14, null, List.of(50.0, 30.0, 20.0), null), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("SET_PROBABILITIES", 3, null, List.of(50.0, 50.0), null), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("REMOVE_SPIKE", 5, null, null, null), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("ADD_SPIKE", 1, "X", null, null), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("ADD_SPIKE", 3, "Y", null, null), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("SET_ROWS", null, null, null, 50_000L), spikes).getType());
        assertEquals("NONE", RowReviewService.sanitise(suggestion("SET_MIN_PAYOUT", null, null, null, -1L), spikes).getType());
    }
}
