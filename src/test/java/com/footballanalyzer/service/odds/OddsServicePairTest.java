package com.footballanalyzer.service.odds;

import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Event;
import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.Team;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OddsServicePairTest {

    private static final LocalDateTime SAT_16 = LocalDateTime.of(2026, 11, 21, 15, 0); // UTC

    private static Match match(long id, String home, String away, LocalDateTime kickoff) {
        return Match.builder().id(id)
                .homeTeam(Team.builder().name(home).build())
                .awayTeam(Team.builder().name(away).build())
                .kickoffTime(kickoff).build();
    }

    private static Event event(String id, String home, String away, LocalDateTime kickoffUtc) {
        return new Event(id, "soccer_epl", OffsetDateTime.of(kickoffUtc, ZoneOffset.UTC), home, away, List.of());
    }

    @Test
    void pairsByTeamsAndKickoff() {
        Match arsenal = match(1, "Arsenal FC", "Brentford FC", SAT_16);
        Match chelsea = match(2, "Chelsea FC", "Burnley FC", SAT_16);
        Match wolves = match(3, "Leeds United FC", "Wolverhampton Wanderers FC", SAT_16.plusDays(1));
        Event e1 = event("e1", "Arsenal", "Brentford", SAT_16);
        Event e2 = event("e2", "Chelsea", "Burnley", SAT_16);
        Event e3 = event("e3", "Leeds United", "Wolverhampton Wanderers", SAT_16.plusDays(1).plusHours(2));
        Event other = event("e4", "Everton", "Fulham", SAT_16);

        Map<Event, Match> pairs = OddsService.pair(List.of(e1, e2, e3, other), List.of(arsenal, chelsea, wolves));
        assertSame(arsenal, pairs.get(e1));
        assertSame(chelsea, pairs.get(e2));
        assertSame(wolves, pairs.get(e3)); // 2 h kick-off difference is within the tolerance
        assertNull(pairs.get(other));
    }

    @Test
    void sameFixtureTooFarApartInTimeIsNotPaired() {
        Match m = match(1, "Arsenal FC", "Brentford FC", SAT_16);
        Event later = event("e", "Arsenal", "Brentford", SAT_16.plusDays(7)); // a week later: another fixture
        assertTrue(OddsService.pair(List.of(later), List.of(m)).isEmpty());
    }

    @Test
    void eachFixtureGetsOneEvent() {
        Match m = match(1, "Arsenal FC", "Brentford FC", SAT_16);
        Event exact = event("a", "Arsenal", "Brentford", SAT_16);
        Event shifted = event("b", "Arsenal", "Brentford", SAT_16.plusHours(20));
        Map<Event, Match> pairs = OddsService.pair(List.of(shifted, exact), List.of(m));
        assertEquals(1, pairs.size());
        assertSame(m, pairs.get(exact)); // the same kick-off wins
    }
}
