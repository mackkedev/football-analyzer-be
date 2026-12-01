package com.footballanalyzer.service;

import com.footballanalyzer.config.FootballDataConfig;
import com.footballanalyzer.integration.footballdata.FootballDataClient;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.MatchesResponse;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.MatchTeam;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

@Slf4j
@Service
@RequiredArgsConstructor
public class FixtureService {

    private final FootballDataClient footballDataClient;
    private final FootballDataConfig footballDataConfig;
    private final LeagueRepository leagueRepository;
    private final TeamRepository teamRepository;
    private final GameweekRepository gameweekRepository;
    private final MatchRepository matchRepository;
    private final ResultService resultService;

    /**
     * Fetch the whole season for all competitions: upcoming matches are stored as fixtures, played matches are
     * stored with their score (one API call per competition).
     */
    @Transactional
    public int syncUpcomingFixtures() {
        int totalSynced = 0;

        for (var entry : footballDataConfig.getCompetitions().entrySet()) {
            String competitionCode = entry.getValue();
            try {
                League league = leagueRepository.findByApiCompetitionCode(competitionCode).orElse(null);
                if (league == null) {
                    log.warn("No league found for competition code: {}", competitionCode);
                    continue;
                }

                MatchesResponse response = footballDataClient.getAllMatches(competitionCode);
                if (response == null || response.getMatches() == null) {
                    log.warn("No matches returned for competition {}", competitionCode);
                    continue;
                }

                int total = response.getMatches().size();
                int saved = 0;
                int skippedFinished = 0;
                int skippedExisting = 0;
                int playedSaved = 0;

                for (FootballDataDtos.Match matchData : response.getMatches()) {
                    String mappedStatus = mapStatus(matchData.getStatus());
                    if ("FINISHED".equals(mappedStatus)) {
                        // The season's played matches, with score: history for form/BTTS stats and match pages
                        try {
                            if (saveFinished(matchData, league)) playedSaved++;
                        } catch (Exception e) {
                            log.error("Error saving played match id={}: {}", matchData.getId(), e.getMessage());
                        }
                        continue;
                    }
                    if ("LIVE".equals(mappedStatus) || "CANCELLED".equals(mappedStatus)) {
                        skippedFinished++;
                        continue;
                    }
                    try {
                        if (saveFixture(matchData, league)) {
                            saved++;
                        } else {
                            skippedExisting++;
                        }
                    } catch (Exception e) {
                        log.error("Error saving match {} (id={}): {}",
                                matchData.getHomeTeam() != null ? matchData.getHomeTeam().getName() + " vs " + matchData.getAwayTeam().getName() : "unknown",
                                matchData.getId(), e.getMessage());
                    }
                }

                totalSynced += saved;
                log.info("Competition {}: {} total, {} played matches saved with result, {} live/cancelled skipped, "
                                + "{} upcoming already existed, {} upcoming newly saved",
                        entry.getKey(), total, playedSaved, skippedFinished, skippedExisting, saved);
            } catch (Exception e) {
                log.error("Failed to sync fixtures for {}: {}", entry.getKey(), e.getMessage());
            }
        }

        log.info("Total fixtures synced: {}", totalSynced);
        return totalSynced;
    }

    /**
     * Save a single fixture from football-data.org match data.
     */
    @Transactional
    public boolean saveFixture(FootballDataDtos.Match data, League league) {
        Integer fixtureId = data.getId();

        if (matchRepository.findByApiFixtureId(fixtureId).isPresent()) {
            return false;
        }

        Match match = createMatch(data, league, mapStatus(data.getStatus()));
        log.debug("Saved fixture: {} vs {} ({})",
                match.getHomeTeam().getName(), match.getAwayTeam().getName(), match.getKickoffTime());
        return true;
    }

    /**
     * Save a played match with its score. Matches already stored (e.g. synced while upcoming) just get their
     * result. Returns true when a result was added.
     */
    private boolean saveFinished(FootballDataDtos.Match data, League league) {
        Match match = matchRepository.findByApiFixtureId(data.getId()).orElse(null);
        if (match == null) {
            match = createMatch(data, league, "FINISHED");
        } else if (match.getResult() != null) {
            return false;
        }
        return resultService.saveResult(match, data.getScore());
    }

    /** Outcome of importing one competition's season. error = why it couldn't be fetched (e.g. "403 FORBIDDEN"). */
    public record SeasonImport(String league, int season, int finished, int saved, int alreadyStored, String error) {}

    /** Earliest season the import goes back to, so a typo can't start a huge import. */
    public static final int MAX_HISTORY_SEASONS = 3;

    /**
     * Imports the played matches (with score) of the {@code seasons} seasons before the current one, for all
     * competitions — the history behind head-to-head stats. One API call per competition and season.
     * Historic matches get no gameweek (gameweeks belong to the current season) and are only stored with a full-time
     * score, so the result sync never picks them up. Each match is saved on its own: one bad match doesn't undo the rest.
     */
    public java.util.List<SeasonImport> importPreviousSeasons(int seasons) {
        int count = Math.max(1, Math.min(seasons, MAX_HISTORY_SEASONS));
        int current = footballDataConfig.getCurrentSeason();
        java.util.List<SeasonImport> out = new java.util.ArrayList<>();

        for (var entry : footballDataConfig.getCompetitions().entrySet()) {
            League league = leagueRepository.findByApiCompetitionCode(entry.getValue()).orElse(null);
            if (league == null) continue;
            for (int season = current - 1; season >= current - count; season--) {
                MatchesResponse response;
                try {
                    response = footballDataClient.getSeasonMatches(entry.getValue(), season);
                } catch (org.springframework.web.reactive.function.client.WebClientResponseException e) {
                    log.warn("Season {} of {} not available: {}", season, entry.getValue(), e.getStatusCode());
                    out.add(new SeasonImport(league.getName(), season, 0, 0, 0, e.getStatusCode().toString()));
                    continue;
                } catch (Exception e) {
                    log.warn("Season {} of {} failed: {}", season, entry.getValue(), e.getMessage());
                    out.add(new SeasonImport(league.getName(), season, 0, 0, 0, e.getClass().getSimpleName()));
                    continue;
                }
                int finished = 0, saved = 0, existing = 0;
                for (FootballDataDtos.Match data : response == null || response.getMatches() == null
                        ? java.util.List.<FootballDataDtos.Match>of() : response.getMatches()) {
                    if (!"FINISHED".equals(mapStatus(data.getStatus())) || !hasFullTimeScore(data)) continue;
                    finished++;
                    if (matchRepository.findByApiFixtureId(data.getId()).isPresent()) {
                        existing++;
                        continue;
                    }
                    try {
                        if (saveHistoric(data, league)) saved++;
                    } catch (Exception e) {
                        log.warn("Could not save historic match id={}: {}", data.getId(), e.getMessage());
                    }
                }
                log.info("History {} {}: {} played, {} saved, {} already stored",
                        entry.getValue(), season, finished, saved, existing);
                out.add(new SeasonImport(league.getName(), season, finished, saved, existing, null));
            }
        }
        return out;
    }

    private static boolean hasFullTimeScore(FootballDataDtos.Match data) {
        return data.getScore() != null && data.getScore().getFullTime() != null
                && data.getScore().getFullTime().getHome() != null && data.getScore().getFullTime().getAway() != null;
    }

    /** A historic match with its result; the match is removed again if the result can't be stored. */
    private boolean saveHistoric(FootballDataDtos.Match data, League league) {
        Match match = createMatch(data, league, "FINISHED", false);
        if (resultService.saveResult(match, data.getScore())) return true;
        matchRepository.delete(match);
        return false;
    }

    private Match createMatch(FootballDataDtos.Match data, League league, String status) {
        return createMatch(data, league, status, true);
    }

    private Match createMatch(FootballDataDtos.Match data, League league, String status, boolean withGameweek) {
        Team homeTeam = getOrCreateTeam(data.getHomeTeam(), league);
        Team awayTeam = getOrCreateTeam(data.getAwayTeam(), league);
        Gameweek gameweek = withGameweek ? getOrCreateGameweek(data.getMatchday(), league) : null;

        LocalDateTime kickoff = OffsetDateTime.parse(data.getUtcDate()).toLocalDateTime();
        Integer fixtureId = data.getId();

        Match match = Match.builder()
                .league(league)
                .gameweek(gameweek)
                .homeTeam(homeTeam)
                .awayTeam(awayTeam)
                .apiFixtureId(fixtureId)
                .kickoffTime(kickoff)
                .status(status)
                .build();

        return matchRepository.save(match);
    }

    private Team getOrCreateTeam(MatchTeam teamInfo, League league) {
        return teamRepository.findByApiTeamId(teamInfo.getId())
                .orElseGet(() -> {
                    Team team = Team.builder()
                            .name(teamInfo.getName())
                            .shortName(teamInfo.getTla())
                            .logoUrl(teamInfo.getCrest())
                            .apiTeamId(teamInfo.getId())
                            .league(league)
                            .build();
                    return teamRepository.save(team);
                });
    }

    private Gameweek getOrCreateGameweek(Integer matchday, League league) {
        if (matchday == null) return null;

        return gameweekRepository.findByLeagueIdAndRoundNumber(league.getId(), matchday)
                .orElseGet(() -> {
                    Gameweek gw = Gameweek.builder()
                            .league(league)
                            .roundNumber(matchday)
                            .label("Matchday " + matchday)
                            .build();
                    return gameweekRepository.save(gw);
                });
    }

    private String mapStatus(String apiStatus) {
        if (apiStatus == null) return "SCHEDULED";
        return switch (apiStatus) {
            case "SCHEDULED", "TIMED" -> "SCHEDULED";
            case "IN_PLAY", "PAUSED" -> "LIVE";
            case "FINISHED" -> "FINISHED";
            case "POSTPONED" -> "POSTPONED";
            case "CANCELLED" -> "CANCELLED";
            default -> "SCHEDULED";
        };
    }
}
