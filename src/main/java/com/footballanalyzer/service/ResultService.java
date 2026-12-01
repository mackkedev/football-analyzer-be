package com.footballanalyzer.service;

import com.footballanalyzer.integration.footballdata.FootballDataClient;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.*;
import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.MatchResult;
import com.footballanalyzer.repository.MatchRepository;
import com.footballanalyzer.repository.MatchResultRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResultService {

    private final FootballDataClient footballDataClient;
    private final MatchRepository matchRepository;
    private final MatchResultRepository matchResultRepository;

    /**
     * Fetch results for every match that has kicked off but has no result yet.
     * One "finished matches" call per competition (instead of one call per match), then the stored status is
     * brought up to date: the fixture sync never updates matches it has already saved, so without this they
     * stay SCHEDULED forever and nothing is ever found to sync.
     */
    @Transactional
    public int syncResults() {
        List<Match> pending = matchRepository.findStartedWithoutResult(LocalDateTime.now(ZoneOffset.UTC));
        if (pending.isEmpty()) {
            log.info("No started matches without a result");
            return 0;
        }

        Map<String, List<Match>> byCompetition = pending.stream()
                .filter(m -> m.getLeague().getApiCompetitionCode() != null && m.getApiFixtureId() != null)
                .collect(Collectors.groupingBy(m -> m.getLeague().getApiCompetitionCode()));

        int synced = 0;
        for (Map.Entry<String, List<Match>> entry : byCompetition.entrySet()) {
            MatchesResponse response = footballDataClient.getMatchesByStatus(entry.getKey(), "FINISHED");
            if (response == null || response.getMatches() == null) {
                log.warn("No finished matches returned for {}", entry.getKey());
                continue;
            }
            Map<Integer, FootballDataDtos.Match> finished = response.getMatches().stream()
                    .collect(Collectors.toMap(FootballDataDtos.Match::getId, m -> m, (a, b) -> a));

            int waiting = 0;
            for (Match match : entry.getValue()) {
                FootballDataDtos.Match data = finished.get(match.getApiFixtureId());
                if (data == null) {
                    waiting++; // still playing, postponed, or not finished in the API yet
                    continue;
                }
                try {
                    if (saveResult(match, data.getScore())) synced++;
                } catch (Exception e) {
                    log.error("Failed to sync result for match {}: {}", match.getId(), e.getMessage());
                }
            }
            log.info("Competition {}: {} started without result, {} not finished yet in the API",
                    entry.getKey(), entry.getValue().size(), waiting);
        }

        log.info("Synced {} match results", synced);
        return synced;
    }

    /**
     * Fetch and store result for a single match using football-data.org.
     * Note: corners and cards are not available on the free tier.
     */
    @Transactional
    public void syncMatchResult(Match match) {
        SingleMatchResponse response = footballDataClient.getMatch(match.getApiFixtureId());
        if (response == null || response.getMatch() == null) {
            log.warn("No data returned for match {}", match.getApiFixtureId());
            return;
        }

        saveResult(match, response.getMatch().getScore());
    }

    /**
     * Stores the final score and marks the match FINISHED. The match must already be saved.
     * Returns false when the score is missing.
     */
    public boolean saveResult(Match match, Score score) {
        if (score == null || score.getFullTime() == null || score.getFullTime().getHome() == null) {
            log.warn("No score data for match {}", match.getApiFixtureId());
            return false;
        }

        int homeGoalsTotal = score.getFullTime().getHome() != null ? score.getFullTime().getHome() : 0;
        int awayGoalsTotal = score.getFullTime().getAway() != null ? score.getFullTime().getAway() : 0;

        Integer homeGoals1st = null;
        Integer awayGoals1st = null;
        Integer homeGoals2nd = null;
        Integer awayGoals2nd = null;

        if (score.getHalfTime() != null) {
            homeGoals1st = score.getHalfTime().getHome();
            awayGoals1st = score.getHalfTime().getAway();
            if (homeGoals1st != null && awayGoals1st != null) {
                homeGoals2nd = homeGoalsTotal - homeGoals1st;
                awayGoals2nd = awayGoalsTotal - awayGoals1st;
            }
        }

        MatchResult result = MatchResult.builder()
                .match(match)
                .homeGoalsTotal(homeGoalsTotal)
                .awayGoalsTotal(awayGoalsTotal)
                .homeGoals1stHalf(homeGoals1st)
                .awayGoals1stHalf(awayGoals1st)
                .homeGoals2ndHalf(homeGoals2nd)
                .awayGoals2ndHalf(awayGoals2nd)
                .goalsTotal(BigDecimal.valueOf(homeGoalsTotal + awayGoalsTotal))
                .build();

        result.calculateDerivedFields();
        matchResultRepository.save(result);
        match.setResult(result);
        match.setStatus("FINISHED");
        matchRepository.save(match);

        log.info("Saved result for {} {} - {} {}",
                match.getHomeTeam().getName(), homeGoalsTotal,
                awayGoalsTotal, match.getAwayTeam().getName());
        return true;
    }
}
