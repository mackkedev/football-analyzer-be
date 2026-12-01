package com.footballanalyzer.service.agent;

import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.model.entity.MatchAssessment;
import com.footballanalyzer.model.entity.StreckSnapshot;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.model.entity.SystemPick;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SettlementAndChangesTest {

    @Test
    void tallyCountsCorrectPerRow() {
        String outcome = "1111111111111";
        SettlementService.Tally t = SettlementService.tally(List.of(
                "1111111111111",   // 13
                "111111111111X",   // 12
                "21111111111X1",   // 11
                "2X2111111111X",   // 9: no prize
                "x111111111111"), outcome); // lower case accepted: 12
        assertEquals(13, t.bestCorrect());
        assertEquals(1, t.rowsByCorrect().get(13));
        assertEquals(2, t.rowsByCorrect().get(12));
        assertEquals(1, t.rowsByCorrect().get(11));
        assertEquals(0, t.rowsByCorrect().get(10));
        assertFalse(t.rowsByCorrect().containsKey(9));
        assertThrows(IllegalArgumentException.class, () -> SettlementService.tally(List.of("111"), outcome));
    }

    @Test
    void playedFileParsesSvenskaSpelFormatAndPlainRows() {
        List<String> expected = List.of("1X21111111112", "222111111111X");
        StringBuilder file = new StringBuilder("Stryktipset\r\n");
        for (String row : expected) file.append("E,").append(String.join(",", row.split(""))).append("\r\n");
        assertEquals(List.of("1X21111111112", "222111111111X"), StryktipsetAgentService.parsePlayedRows(file.toString(), 13));
        assertEquals(List.of("1X21111111112"), StryktipsetAgentService.parsePlayedRows("1x2 1111 111 112\n", 13));
        assertThrows(IllegalArgumentException.class, () -> StryktipsetAgentService.parsePlayedRows("E,1,X\n", 13));
        assertThrows(IllegalArgumentException.class, () -> StryktipsetAgentService.parsePlayedRows("", 13));
    }

    @Test
    void changesFlagStreckMovesOverThresholdAndNewPicks() {
        List<StreckSnapshot> fri = List.of(streck(1, 42, 28, 30), streck(2, 50, 27, 23));
        List<StreckSnapshot> sat = List.of(streck(1, 34, 28, 38), streck(2, 53, 25, 22));
        List<SystemPick> friPicks = List.of(pick(1, "1X"), pick(2, "1"));
        List<SystemPick> satPicks = List.of(pick(1, "X2"), pick(2, "1"));

        List<ChangeDetector.Change> changes = ChangeDetector.detect(fri, sat, List.of(assess(1, .40, .30, .30)),
                List.of(assess(1, .36, .30, .34)), friPicks, satPicks, 5);

        assertEquals(List.of("PICK", "STRECK", "STRECK", "ASSESSMENT"), changes.stream().map(ChangeDetector.Change::type).toList());
        assertTrue(changes.stream().allMatch(c -> c.matchNo() == 1), "match 2 moved only 3 pp");
        assertEquals("Byt 1X → X2.", changes.get(0).message());
    }

    @Test
    void csvImportParsesHeaderPercentAndDecimalComma() {
        List<StreckValue> v = StryktipsetAgentService.parseCsv("nr;1;X;2\n1;72;18;10\n2;55,5 %;26;18,5\n\n");
        assertEquals(2, v.size());
        assertEquals(55.5, v.get(1).s1());
        assertEquals(18.5, v.get(1).s2());
        assertThrows(IllegalArgumentException.class, () -> StryktipsetAgentService.parseCsv("1;72;18"));
        assertThrows(IllegalArgumentException.class, () -> StryktipsetAgentService.parseCsv("1;72;18;10\nx;1;2;3"));
    }

    @Test
    void publicBiasShowsHowOftenSignsCameInPerStreckBucket() {
        List<StryktipsetEvent> events = new ArrayList<>();
        // 4 matches with a 70 % favourite on 1: it wins twice. X at 20 % wins twice.
        String[] results = {"1", "1", "X", "X"};
        for (String r : results) events.add(event(70, 20, 10, r));
        PublicBiasService.Bias bias = PublicBiasService.compute("stryktipset", events);
        assertEquals(4, bias.matches());
        PublicBiasService.Group fav = bias.favourites().get(1); // ≥ 60 %
        assertEquals(4, fav.signs());
        assertEquals(70.0, fav.streckPct());
        assertEquals(50.0, fav.actualPct());
        assertEquals(-20.0, fav.edgePp());
        PublicBiasService.Group x = bias.bySign().get(1);
        assertEquals(20.0, x.streckPct());
        assertEquals(50.0, x.actualPct());
    }

    @Test
    void ruleBasedPostMortemNamesPublicAndOwnMistakes() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        LessonService lessons = new LessonService(new com.footballanalyzer.config.AgentProperties(), mapper,
                null, null, null, null, null, null, null, null, null);
        var facts = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("""
                {"drawNumber": 4981, "upsets": 3, "publicFavouriteLost": 2,
                 "coupon": {"bestCorrect": 11},
                 "agentVsMarket": {"matchesAgentCloser": 1, "matchesMarketCloser": 4, "logScoreDiff": -0.2},
                 "matches": [
                   {"matchNo": 6, "match": "Manchester City – Newcastle", "outcome": "2", "publicWrong": true,
                    "publicFavourite": "1", "publicFavouriteStreck": 68, "agentOnOutcome": 22, "marketOnOutcome": 20,
                    "rowsWithOutcome": 120},
                   {"matchNo": 3, "match": "Bournemouth – Fulham", "outcome": "X", "spike": "1", "spikeFailed": true,
                    "agentOnOutcome": 24, "marketOnOutcome": 28, "rowsWithOutcome": 0},
                   {"matchNo": 1, "match": "Arsenal – Brentford", "outcome": "2", "excluded": "2", "excludedCameIn": true,
                    "rowsWithOutcome": 0}
                 ]}""");
        var review = lessons.ruleBasedReview(facts);
        assertTrue(review.path("publicMistakes").get(0).asText().contains("68 %"));
        assertEquals(3, review.path("ownMistakes").size()); // failed spike, excluded sign that came in, lowered X
        String allLessons = review.path("lessons").toString();
        assertTrue(allLessons.contains("Skrällvecka"));
        assertTrue(allLessons.contains("Spika"));
        assertTrue(allLessons.contains("rödmarkera"));
        assertTrue(allLessons.contains("2 match(er)"));
        assertTrue(review.path("lessons").size() <= LessonService.MAX_LESSONS);
        assertTrue(review.path("summary").asText().contains("11 rätt"));
    }

    private static StryktipsetEvent event(double s1, double sx, double s2, String result) {
        StryktipsetEvent e = new StryktipsetEvent();
        e.setDraw(StryktipsetDraw.builder().product("stryktipset").build());
        e.setSf1(BigDecimal.valueOf(s1));
        e.setSfX(BigDecimal.valueOf(sx));
        e.setSf2(BigDecimal.valueOf(s2));
        e.setActualResult(result);
        return e;
    }

    private static StreckSnapshot streck(int no, double s1, double sx, double s2) {
        return StreckSnapshot.builder().eventNumber(no).s1(BigDecimal.valueOf(s1)).sX(BigDecimal.valueOf(sx))
                .s2(BigDecimal.valueOf(s2)).build();
    }

    private static SystemPick pick(int no, String signs) {
        return SystemPick.builder().eventNumber(no).signs(signs).build();
    }

    private static MatchAssessment assess(int no, double p1, double px, double p2) {
        return MatchAssessment.builder().eventNumber(no).p1(BigDecimal.valueOf(p1)).pX(BigDecimal.valueOf(px))
                .p2(BigDecimal.valueOf(p2)).build();
    }
}
