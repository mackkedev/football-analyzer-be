package com.footballanalyzer.service;

import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.Head2Head;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.TeamRecord;
import com.footballanalyzer.model.dto.Dtos.HeadToHeadDto;
import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.MatchResult;
import com.footballanalyzer.model.entity.Team;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HeadToHeadServiceTest {

    private static final Team ARS = Team.builder().id(1L).name("Arsenal FC").build();
    private static final Team BRE = Team.builder().id(2L).name("Brentford FC").build();

    private static Match meeting(Team home, Team away, int h, int a, int year) {
        return Match.builder().homeTeam(home).awayTeam(away)
                .kickoffTime(LocalDateTime.of(year, 3, 1, 15, 0))
                .result(MatchResult.builder().homeGoalsTotal(h).awayGoalsTotal(a).build()).build();
    }

    @Test
    void statsSeenFromTodaysHomeTeamWhateverTheVenue() {
        List<Match> newestFirst = List.of(
                meeting(BRE, ARS, 1, 2, 2026),   // Arsenal won away
                meeting(ARS, BRE, 1, 1, 2025),   // draw, both scored
                meeting(ARS, BRE, 3, 0, 2025),   // win, over 2.5
                meeting(BRE, ARS, 2, 1, 2024));  // loss, both scored, over 2.5
        HeadToHeadDto dto = HeadToHeadService.fromMeetings(newestFirst, ARS.getId());
        assertEquals(4, dto.getNumberOfMatches());
        assertEquals(2, dto.getHomeWins());
        assertEquals(1, dto.getDraws());
        assertEquals(1, dto.getHomeLosses());
        assertEquals(2.8, dto.getGoalsPerMatch()); // 11 goals / 4
        assertEquals(3, dto.getBttsCount());
        assertEquals(3, dto.getOver25Count());
        assertEquals("db", dto.getSource());
        assertEquals("Brentford FC", dto.getMeetings().get(0).getHomeTeam());
        assertEquals(2, dto.getMeetings().get(0).getAwayGoals());

        HeadToHeadDto none = HeadToHeadService.fromMeetings(List.of(), ARS.getId());
        assertEquals(0, none.getNumberOfMatches());
        assertNull(none.getGoalsPerMatch());
    }

    @Test
    void footballDataSummary() {
        Head2Head h = new Head2Head();
        h.setNumberOfMatches(5);
        h.setTotalGoals(14);
        TeamRecord home = new TeamRecord();
        home.setWins(3);
        home.setDraws(1);
        home.setLosses(1);
        h.setHomeTeam(home);
        HeadToHeadDto dto = HeadToHeadService.fromApiSummary(h);
        assertEquals(5, dto.getNumberOfMatches());
        assertEquals(3, dto.getHomeWins());
        assertEquals(2.8, dto.getGoalsPerMatch());
        assertNull(dto.getBttsCount());
        assertEquals("api", dto.getSource());
        assertEquals(0, HeadToHeadService.fromApiSummary(null).getNumberOfMatches());
    }
}
