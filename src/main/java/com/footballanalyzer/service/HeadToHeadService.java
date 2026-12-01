package com.footballanalyzer.service;

import com.footballanalyzer.integration.footballdata.FootballDataClient;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.Head2Head;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.SingleMatchResponse;
import com.footballanalyzer.model.dto.Dtos.HeadToHeadDto;
import com.footballanalyzer.model.dto.Dtos.MeetingDto;
import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.MatchResult;
import com.footballanalyzer.repository.MatchRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Head-to-head record of a match's two teams. Computed from our stored results (all imported seasons) when there
 * are enough meetings; otherwise football-data's summary (/matches/{id} → head2head), cached since the free API
 * tier is rate limited.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HeadToHeadService {

    /** Meetings looked at. */
    static final int MAX_MEETINGS = 10;
    /** Fewer stored meetings than this → ask football-data, which may know more. */
    static final int MIN_STORED_MEETINGS = 3;
    private static final Duration TTL = Duration.ofHours(12);

    private final MatchRepository matchRepository;
    private final FootballDataClient footballDataClient;

    private record Cached(HeadToHeadDto value, Instant at) {}

    private final Map<Long, Cached> apiCache = new ConcurrentHashMap<>();

    /** Empty when the match is unknown; a DTO with 0 meetings when nothing is known. */
    @Transactional(readOnly = true)
    public Optional<HeadToHeadDto> forMatch(Long matchId) {
        Optional<Match> found = matchRepository.findById(matchId);
        if (found.isEmpty()) return Optional.empty();
        Match match = found.get();
        Long homeId = match.getHomeTeam().getId();

        List<Match> meetings = matchRepository.findMeetings(homeId, match.getAwayTeam().getId(),
                        PageRequest.of(0, MAX_MEETINGS + 1)).stream()
                .filter(m -> !m.getId().equals(matchId))
                .limit(MAX_MEETINGS)
                .toList();
        HeadToHeadDto stored = fromMeetings(meetings, homeId);
        if (meetings.size() >= MIN_STORED_MEETINGS) return Optional.of(stored);

        HeadToHeadDto api = fromApi(match);
        // Use football-data's summary only when it knows more meetings than we do
        return Optional.of(api != null && api.getNumberOfMatches() > meetings.size() ? api : stored);
    }

    private HeadToHeadDto fromApi(Match match) {
        Cached hit = apiCache.get(match.getId());
        if (hit != null && hit.at().plus(TTL).isAfter(Instant.now())) return hit.value();
        SingleMatchResponse response = footballDataClient.getMatch(match.getApiFixtureId());
        if (response == null) return null; // failed: try again next time
        HeadToHeadDto dto = fromApiSummary(response.getHead2head());
        apiCache.put(match.getId(), new Cached(dto, Instant.now()));
        return dto;
    }

    /** Stats of stored meetings (most recent first), seen from the team {@code homeId}. */
    static HeadToHeadDto fromMeetings(List<Match> meetings, Long homeId) {
        int wins = 0, draws = 0, losses = 0, goals = 0, btts = 0, over25 = 0;
        List<MeetingDto> list = new java.util.ArrayList<>();
        for (Match m : meetings) {
            MatchResult r = m.getResult();
            int h = r.getHomeGoalsTotal(), a = r.getAwayGoalsTotal();
            boolean ourHome = homeId.equals(m.getHomeTeam().getId());
            int own = ourHome ? h : a, other = ourHome ? a : h;
            if (own > other) wins++;
            else if (own == other) draws++;
            else losses++;
            goals += h + a;
            if (h > 0 && a > 0) btts++;
            if (h + a > 2) over25++;
            list.add(MeetingDto.builder().kickoffTime(m.getKickoffTime())
                    .homeTeam(m.getHomeTeam().getName()).awayTeam(m.getAwayTeam().getName())
                    .homeGoals(h).awayGoals(a).build());
        }
        int n = meetings.size();
        return HeadToHeadDto.builder()
                .numberOfMatches(n)
                .homeWins(wins).draws(draws).homeLosses(losses)
                .goalsPerMatch(n == 0 ? null : Math.round(goals * 10.0 / n) / 10.0)
                .bttsCount(n == 0 ? null : btts)
                .over25Count(n == 0 ? null : over25)
                .source("db")
                .meetings(list)
                .build();
    }

    /** football-data's homeTeam record belongs to this fixture's home team. */
    static HeadToHeadDto fromApiSummary(Head2Head h) {
        int n = h == null || h.getNumberOfMatches() == null ? 0 : h.getNumberOfMatches();
        if (n == 0) return HeadToHeadDto.builder().numberOfMatches(0).source("api").meetings(List.of()).build();
        var home = h.getHomeTeam();
        return HeadToHeadDto.builder()
                .numberOfMatches(n)
                .homeWins(home == null ? null : home.getWins())
                .draws(home == null ? null : home.getDraws())
                .homeLosses(home == null ? null : home.getLosses())
                .goalsPerMatch(h.getTotalGoals() == null ? null : Math.round(h.getTotalGoals() * 10.0 / n) / 10.0)
                .source("api")
                .meetings(List.of())
                .build();
    }
}
