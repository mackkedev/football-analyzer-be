package com.footballanalyzer.service;

import com.footballanalyzer.config.FootballDataConfig;
import com.footballanalyzer.integration.footballdata.FootballDataClient;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.StandingsResponse;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.StandingGroup;
import com.footballanalyzer.integration.footballdata.dto.FootballDataDtos.TableEntry;
import com.footballanalyzer.model.entity.League;
import com.footballanalyzer.model.entity.Team;
import com.footballanalyzer.model.entity.TeamForm;
import com.footballanalyzer.repository.LeagueRepository;
import com.footballanalyzer.repository.TeamFormRepository;
import com.footballanalyzer.repository.TeamRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class TeamFormService {

    private final FootballDataClient footballDataClient;
    private final FootballDataConfig footballDataConfig;
    private final LeagueRepository leagueRepository;
    private final TeamRepository teamRepository;
    private final TeamFormRepository teamFormRepository;
    private final com.footballanalyzer.repository.MatchRepository matchRepository;

    /**
     * Sync league standings → team_form for all competitions.
     * Populates position, W/D/L, goals, form string, home/away splits.
     */
    @Transactional
    public int syncStandings() {
        int totalSynced = 0;

        for (var entry : footballDataConfig.getCompetitions().entrySet()) {
            String competitionCode = entry.getValue();
            try {
                League league = leagueRepository.findByApiCompetitionCode(competitionCode).orElse(null);
                if (league == null) {
                    log.warn("No league found for competition code: {}", competitionCode);
                    continue;
                }

                StandingsResponse response = footballDataClient.getStandings(competitionCode);
                if (response == null || response.getStandings() == null) {
                    log.warn("No standings returned for competition {}", competitionCode);
                    continue;
                }

                List<TableEntry> totalTable = getTable(response, "TOTAL");
                List<TableEntry> homeTable  = getTable(response, "HOME");
                List<TableEntry> awayTable  = getTable(response, "AWAY");

                if (totalTable == null || totalTable.isEmpty()) {
                    log.warn("No TOTAL standings table for {}", competitionCode);
                    continue;
                }

                int season = footballDataConfig.getCurrentSeason();
                int saved = 0;

                for (TableEntry total : totalTable) {
                    try {
                        Team team = teamRepository.findByApiTeamId(total.getTeam().getId()).orElse(null);
                        if (team == null) {
                            log.debug("Team not found in DB for API id {}, skipping", total.getTeam().getId());
                            continue;
                        }

                        TableEntry home = findEntry(homeTable, total.getTeam().getId());
                        TableEntry away = findEntry(awayTable, total.getTeam().getId());

                        TeamForm form = teamFormRepository
                                .findByTeamIdAndLeagueIdAndSeason(team.getId(), league.getId(), season)
                                .orElse(TeamForm.builder().team(team).league(league).season(season).build());

                        int played     = orZero(total.getPlayedGames());
                        int goalsFor   = orZero(total.getGoalsFor());
                        int goalsAgainst = orZero(total.getGoalsAgainst());

                        form.setLeaguePosition(total.getPosition());
                        form.setMatchesPlayed(played);
                        form.setWins(orZero(total.getWon()));
                        form.setDraws(orZero(total.getDraw()));
                        form.setLosses(orZero(total.getLost()));
                        form.setGoalsScored(goalsFor);
                        form.setGoalsConceded(goalsAgainst);
                        form.setLast5Form(formatForm(total.getForm()));

                        if (played > 0) {
                            form.setAvgGoalsScored(bd(goalsFor).divide(bd(played), 2, RoundingMode.HALF_UP));
                            form.setAvgGoalsConceded(bd(goalsAgainst).divide(bd(played), 2, RoundingMode.HALF_UP));
                        }

                        if (home != null) {
                            form.setHomeWins(orZero(home.getWon()));
                            form.setHomeDraws(orZero(home.getDraw()));
                            form.setHomeLosses(orZero(home.getLost()));
                        }
                        if (away != null) {
                            form.setAwayWins(orZero(away.getWon()));
                            form.setAwayDraws(orZero(away.getDraw()));
                            form.setAwayLosses(orZero(away.getLost()));
                        }

                        applyResultStats(form, team, league);
                        teamFormRepository.save(form);
                        saved++;
                    } catch (Exception e) {
                        log.error("Error saving form for team {} (id={}): {}",
                                total.getTeam().getName(), total.getTeam().getId(), e.getMessage());
                    }
                }

                totalSynced += saved;
                log.info("Competition {}: {} team forms synced", entry.getKey(), saved);
            } catch (Exception e) {
                log.error("Failed to sync standings for {}: {}", entry.getKey(), e.getMessage());
            }
        }

        log.info("Total team forms synced: {}", totalSynced);
        return totalSynced;
    }

    private List<TableEntry> getTable(StandingsResponse response, String type) {
        return response.getStandings().stream()
                .filter(sg -> type.equals(sg.getType()))
                .findFirst()
                .map(StandingGroup::getTable)
                .orElse(null);
    }

    private TableEntry findEntry(List<TableEntry> table, Integer apiTeamId) {
        if (table == null) return null;
        return table.stream()
                .filter(e -> apiTeamId.equals(e.getTeam().getId()))
                .findFirst()
                .orElse(null);
    }

    /** API returns "W,W,D,L,W" → we want "WWDLW" (last 5). */
    /**
     * BTTS, over 2.5 and "more goals in the 2nd half" percentages from this season's stored results in the league
     * (Sync Fixtures saves them). Left empty when the team has no stored results, so nobody reads 0 % as a fact.
     */
    private void applyResultStats(TeamForm form, Team team, League league) {
        List<com.footballanalyzer.model.entity.Match> played = matchRepository
                .findPlayedForTeam(team.getId(), footballDataConfig.seasonStart(),
                        org.springframework.data.domain.Pageable.unpaged())
                .stream()
                .filter(m -> m.getLeague().getId().equals(league.getId()))
                .toList();
        if (played.isEmpty()) {
            form.setBttsPercentage(null);
            form.setOver25Percentage(null);
            form.setMoreGoals2ndHalfPct(null);
            return;
        }

        long btts = played.stream().filter(m -> Boolean.TRUE.equals(m.getResult().getBtts())).count();
        long over25 = played.stream().filter(m -> m.getResult().getHomeGoalsTotal()
                + m.getResult().getAwayGoalsTotal() > 2).count();
        // Half-time scores can be missing; only count matches where the halves are known
        List<Boolean> halves = played.stream().map(m -> m.getResult().getMoreGoals2ndHalf())
                .filter(java.util.Objects::nonNull).toList();

        form.setBttsPercentage(percent(btts, played.size()));
        form.setOver25Percentage(percent(over25, played.size()));
        form.setMoreGoals2ndHalfPct(halves.isEmpty() ? null
                : percent(halves.stream().filter(Boolean::booleanValue).count(), halves.size()));
        // football-data's standings often leave "form" empty; fall back to the stored results
        if (form.getLast5Form() == null || form.getLast5Form().isBlank()) {
            form.setLast5Form(lastFiveForm(played, team.getId()));
        }
        // No HOME/AWAY standings (free API tier): count them from the stored results instead
        int apiSplit = orZero(form.getHomeWins()) + orZero(form.getHomeDraws()) + orZero(form.getHomeLosses())
                + orZero(form.getAwayWins()) + orZero(form.getAwayDraws()) + orZero(form.getAwayLosses());
        if (apiSplit == 0) {
            int[] r = homeAwayRecord(played, team.getId());
            form.setHomeWins(r[0]);
            form.setHomeDraws(r[1]);
            form.setHomeLosses(r[2]);
            form.setAwayWins(r[3]);
            form.setAwayDraws(r[4]);
            form.setAwayLosses(r[5]);
        }
    }

    /** {homeW, homeD, homeL, awayW, awayD, awayL} of the team in the given played matches. */
    static int[] homeAwayRecord(List<com.footballanalyzer.model.entity.Match> played, Long teamId) {
        int[] r = new int[6];
        for (var m : played) {
            var res = m.getResult();
            if (res == null || res.getHomeGoalsTotal() == null || res.getAwayGoalsTotal() == null) continue;
            boolean home = teamId.equals(m.getHomeTeam().getId());
            int own = home ? res.getHomeGoalsTotal() : res.getAwayGoalsTotal();
            int other = home ? res.getAwayGoalsTotal() : res.getHomeGoalsTotal();
            int outcome = own > other ? 0 : own == other ? 1 : 2;
            r[(home ? 0 : 3) + outcome]++;
        }
        return r;
    }

    /**
     * "WWDLW" from the team's last five played matches, oldest first (like the standings form), or null when none.
     * @param playedNewestFirst matches with results, most recent first
     */
    static String lastFiveForm(List<com.footballanalyzer.model.entity.Match> playedNewestFirst, Long teamId) {
        StringBuilder sb = new StringBuilder();
        for (var m : playedNewestFirst.stream().limit(5).toList()) {
            var r = m.getResult();
            if (r == null || r.getHomeGoalsTotal() == null || r.getAwayGoalsTotal() == null) continue;
            int own = teamId.equals(m.getHomeTeam().getId()) ? r.getHomeGoalsTotal() : r.getAwayGoalsTotal();
            int other = teamId.equals(m.getHomeTeam().getId()) ? r.getAwayGoalsTotal() : r.getHomeGoalsTotal();
            sb.insert(0, own > other ? 'W' : own == other ? 'D' : 'L');
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static BigDecimal percent(long count, long total) {
        return BigDecimal.valueOf(count * 100.0 / total).setScale(2, RoundingMode.HALF_UP);
    }

    private String formatForm(String form) {
        if (form == null) return null;
        String stripped = form.replace(",", "");
        return stripped.length() > 5 ? stripped.substring(stripped.length() - 5) : stripped;
    }

    private int orZero(Integer value) {
        return value != null ? value : 0;
    }

    private BigDecimal bd(int value) {
        return BigDecimal.valueOf(value);
    }
}
