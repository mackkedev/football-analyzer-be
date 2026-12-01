package com.footballanalyzer.service;

import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.MatchResult;
import com.footballanalyzer.model.entity.Team;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TeamFormLastFiveTest {

    private static final Team US = Team.builder().id(1L).name("Us").build();
    private static final Team THEM = Team.builder().id(2L).name("Them").build();

    private static Match played(boolean home, int ownGoals, int otherGoals) {
        MatchResult r = MatchResult.builder()
                .homeGoalsTotal(home ? ownGoals : otherGoals)
                .awayGoalsTotal(home ? otherGoals : ownGoals)
                .build();
        return Match.builder().homeTeam(home ? US : THEM).awayTeam(home ? THEM : US).result(r).build();
    }

    @Test
    void lastFiveOldestFirstFromTheTeamsSide() {
        // Newest first: won away 2-1, drew 0-0, lost at home 1-3, won 2-0, won away 3-1, (6th ignored) lost
        List<Match> newestFirst = List.of(
                played(false, 2, 1), played(true, 0, 0), played(true, 1, 3), played(true, 2, 0), played(false, 3, 1),
                played(true, 0, 1));
        assertEquals("WWLDW", TeamFormService.lastFiveForm(newestFirst, US.getId()));
    }

    @Test
    void fewerMatchesAndNone() {
        assertEquals("LW", TeamFormService.lastFiveForm(List.of(played(true, 1, 0), played(false, 0, 2)), US.getId()));
        assertNull(TeamFormService.lastFiveForm(new ArrayList<>(), US.getId()));
    }

    @Test
    void homeAndAwayRecordFromStoredResults() {
        List<Match> played = List.of(
                played(true, 2, 0), played(true, 1, 1), played(false, 0, 1), played(false, 3, 3), played(false, 2, 1));
        assertArrayEquals(new int[]{1, 1, 0, 1, 1, 1}, TeamFormService.homeAwayRecord(played, US.getId()));
        assertArrayEquals(new int[6], TeamFormService.homeAwayRecord(List.of(), US.getId()));
    }
}
