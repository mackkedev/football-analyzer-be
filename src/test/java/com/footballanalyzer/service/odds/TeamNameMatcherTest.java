package com.footballanalyzer.service.odds;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TeamNameMatcherTest {

    @Test
    void tokensDropAccentsPrefixesAndYears() {
        assertEquals(Set.of("bayern", "munchen"), TeamNameMatcher.tokens("FC Bayern München"));
        assertEquals(Set.of("bayern", "munchen"), TeamNameMatcher.tokens("Bayern Munich"));
        assertEquals(Set.of("mainz"), TeamNameMatcher.tokens("1. FSV Mainz 05"));
        assertEquals(Set.of("brighton", "hove", "albion"), TeamNameMatcher.tokens("Brighton & Hove Albion FC"));
        assertEquals(Set.of("brighton", "hove", "albion"), TeamNameMatcher.tokens("Brighton and Hove Albion"));
        assertEquals(Set.of("internazionale", "milan"), TeamNameMatcher.tokens("Inter Milan"));
    }

    @Test
    void sameClubAcrossProviders() {
        String[][] pairs = {
                {"Arsenal FC", "Arsenal"},
                {"Wolverhampton Wanderers FC", "Wolverhampton Wanderers"},
                {"Tottenham Hotspur FC", "Tottenham Hotspur"},
                {"1. FC Union Berlin", "Union Berlin"},
                {"Bayer 04 Leverkusen", "Bayer Leverkusen"},
                {"Borussia Mönchengladbach", "Borussia Monchengladbach"},
                {"FC Internazionale Milano", "Inter Milan"},
                {"Club Atlético de Madrid", "Atlético Madrid"},
                {"RC Celta de Vigo", "Celta Vigo"},
                {"Deportivo Alavés", "Alavés"},
                {"Sheffield Wednesday FC", "Sheffield Wednesday"},
        };
        for (String[] p : pairs) {
            assertTrue(TeamNameMatcher.similarity(p[0], p[1]) >= 1.5, p[0] + " ↔ " + p[1]);
        }
    }

    @Test
    void closestClubWinsWhenNamesShareTokens() {
        assertTrue(TeamNameMatcher.similarity("AC Milan", "AC Milan")
                > TeamNameMatcher.similarity("AC Milan", "FC Internazionale Milano"));
        assertTrue(TeamNameMatcher.similarity("Atlético Madrid", "Club Atlético de Madrid")
                > TeamNameMatcher.similarity("Atlético Madrid", "Real Madrid CF"));
        assertTrue(TeamNameMatcher.similarity("Sheffield United", "Sheffield United FC")
                > TeamNameMatcher.similarity("Sheffield United", "Sheffield Wednesday FC"));
        assertEquals(0, TeamNameMatcher.similarity("Arsenal", "Chelsea FC"));
    }

    @Test
    void fixtureNeedsBothTeamsHomeAndAway() {
        assertTrue(TeamNameMatcher.fixtureScore("Leeds United", "Wolverhampton Wanderers",
                "Leeds United FC", "Wolverhampton Wanderers FC") > 3);
        // Swapped home/away is a different fixture
        assertEquals(-1, TeamNameMatcher.fixtureScore("Wolverhampton Wanderers", "Leeds United",
                "Leeds United FC", "Wolverhampton Wanderers FC"));
        assertEquals(-1, TeamNameMatcher.fixtureScore("Arsenal", "Brentford", "Arsenal FC", "Chelsea FC"));
    }

    @Test
    void singleLetterIsAnAbbreviation() {
        // Svenska Spel's "Sheffield W" / "Sheffield U" must not tie between the two Sheffield clubs
        assertTrue(TeamNameMatcher.similarity("Sheffield W", "Sheffield Wednesday FC")
                > TeamNameMatcher.similarity("Sheffield W", "Sheffield United FC"));
        assertTrue(TeamNameMatcher.similarity("Sheffield U", "Sheffield United FC")
                > TeamNameMatcher.similarity("Sheffield U", "Sheffield Wednesday FC"));
        assertEquals(2.0, TeamNameMatcher.similarity("Sheffield W", "Sheffield Wednesday FC"), 1e-9);
        assertEquals(0, TeamNameMatcher.similarity("Sheffield W", "Wolverhampton Wanderers FC"));
    }
}
