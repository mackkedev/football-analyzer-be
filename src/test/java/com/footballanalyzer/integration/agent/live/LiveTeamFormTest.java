package com.footballanalyzer.integration.agent.live;

import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.MatchResult;
import com.footballanalyzer.model.entity.Team;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The agent's form comes from the stored results, oldest first in the string, newest last. */
class LiveTeamFormTest {

    private static final Team LEEDS = team(1L, "Leeds United FC");
    private static final Team COVENTRY = team(2L, "Coventry City FC");
    private static final Team ARSENAL = team(3L, "Arsenal FC");

    private static Team team(Long id, String name) {
        Team t = new Team();
        t.setId(id);
        t.setName(name);
        return t;
    }

    private static Match match(Team home, Team away, int hg, int ag, int day) {
        Match m = new Match();
        m.setHomeTeam(home);
        m.setAwayTeam(away);
        m.setKickoffTime(LocalDateTime.of(2026, 11, day, 15, 0));
        MatchResult r = new MatchResult();
        r.setHomeGoalsTotal(hg);
        r.setAwayGoalsTotal(ag);
        m.setResult(r);
        return m;
    }

    @Test
    void lastFiveFromResultsNewestLast() {
        // Newest first, as the repository returns them
        List<Match> played = List.of(
                match(LEEDS, COVENTRY, 2, 1, 22),   // V
                match(ARSENAL, LEEDS, 1, 1, 15),    // O
                match(LEEDS, ARSENAL, 0, 3, 8));    // F
        assertEquals("FOV", LiveTeamNewsProvider.lastFive(played, 1L));
        assertEquals("F", LiveTeamNewsProvider.lastFive(List.of(played.get(0)), 2L));
        assertNull(LiveTeamNewsProvider.lastFive(List.of(), 1L));
    }

    @Test
    void describesVenueOpponentAndScore() {
        assertEquals("2026-11-15 borta mot Arsenal FC 1–1 (O)",
                LiveTeamNewsProvider.describe(match(ARSENAL, LEEDS, 1, 1, 15), 1L));
        assertEquals("2026-11-22 hemma mot Coventry City FC 2–1 (V)",
                LiveTeamNewsProvider.describe(match(LEEDS, COVENTRY, 2, 1, 22), 1L));
    }
}
