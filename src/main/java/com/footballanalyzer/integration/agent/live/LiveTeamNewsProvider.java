package com.footballanalyzer.integration.agent.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.footballanalyzer.integration.agent.AgentProviders.TeamFormInfo;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNews;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNewsProvider;
import com.footballanalyzer.config.FootballDataConfig;
import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.Team;
import com.footballanalyzer.model.entity.TeamForm;
import com.footballanalyzer.repository.MatchRepository;
import com.footballanalyzer.repository.TeamFormRepository;
import com.footballanalyzer.repository.TeamRepository;
import com.footballanalyzer.service.odds.TeamNameMatcher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Team news for the 'live' profile.
 * <ul>
 *   <li>Injuries and suspensions: API-Football (/teams?search, /injuries), only when API_FOOTBALL_KEY is set.</li>
 *   <li>Form: the last five from the stored football-data.org results, plus the table position and record from
 *   team_form (top leagues + Championship).</li>
 * </ul>
 * Whatever isn't found comes back with known = false, so the agent marks it as uncertain instead of guessing.
 */
@Slf4j
@Component
@Profile("live")
public class LiveTeamNewsProvider implements TeamNewsProvider {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final TeamRepository teamRepository;
    private final TeamFormRepository teamFormRepository;
    private final MatchRepository matchRepository;
    private final FootballDataConfig footballDataConfig;
    private final String apiKey;
    private final int season;
    private final WebClient webClient;

    public LiveTeamNewsProvider(TeamRepository teamRepository, TeamFormRepository teamFormRepository,
                                MatchRepository matchRepository, FootballDataConfig footballDataConfig,
                                @Value("${matchiq.api-football.api-key:}") String apiKey,
                                @Value("${matchiq.api-football.base-url:https://v3.football.api-sports.io}") String baseUrl,
                                @Value("${matchiq.api-football.season:2026}") int season) {
        this.teamRepository = teamRepository;
        this.teamFormRepository = teamFormRepository;
        this.matchRepository = matchRepository;
        this.footballDataConfig = footballDataConfig;
        this.apiKey = apiKey;
        this.season = season;
        this.webClient = WebClient.builder().baseUrl(baseUrl).defaultHeader("x-apisports-key", apiKey == null ? "" : apiKey).build();
    }

    private boolean newsEnabled() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.startsWith("${");
    }

    @Override
    public TeamNews news(String team) {
        if (!newsEnabled()) {
            return TeamNews.unknown(team, "Ingen nyhetskälla konfigurerad (API_FOOTBALL_KEY saknas).");
        }
        try {
            JsonNode teams = get("/teams", java.util.Map.of("search", searchTerm(team)));
            Optional<JsonNode> match = best(teams, team);
            if (match.isEmpty()) return TeamNews.unknown(team, "Laget hittades inte hos API-Football.");
            int teamId = match.get().path("team").path("id").asInt();

            JsonNode injuries = get("/injuries", java.util.Map.of("team", teamId, "season", season));
            LocalDate today = LocalDate.now();
            List<String> absences = new ArrayList<>();
            for (JsonNode row : injuries.path("response")) {
                LocalDate fixtureDate = parseDate(row.path("fixture").path("date").asText(null));
                // Only entries for the coming week's fixtures are relevant
                if (fixtureDate == null || fixtureDate.isBefore(today) || fixtureDate.isAfter(today.plusDays(7))) continue;
                JsonNode player = row.path("player");
                String entry = player.path("name").asText("?") + " – " + player.path("reason").asText("okänd orsak")
                        + " (" + player.path("type").asText("") + ")";
                if (!absences.contains(entry)) absences.add(entry);
            }
            return new TeamNews(team, true, absences, List.of(), "API-Football");
        } catch (Exception e) {
            log.warn("API-Football news for {} failed: {}", team, e.getMessage());
            return TeamNews.unknown(team, "API-Football svarade inte (" + e.getClass().getSimpleName() + ").");
        }
    }

    @Override
    public TeamFormInfo form(String team) {
        Optional<Team> found = teamRepository.findAll().stream()
                .filter(t -> TeamNameMatcher.similarity(t.getName(), team) >= TeamNameMatcher.MIN_TEAM_SIMILARITY)
                .max(Comparator.comparingDouble(t -> TeamNameMatcher.similarity(t.getName(), team)));
        if (found.isEmpty()) return TeamFormInfo.unknown(team, "Laget finns inte i formdatan (football-data.org).");
        Long teamId = found.get().getId();

        // The last five from the stored results (kept fresh by the result sync), not the standings' form string,
        // which football-data often leaves empty and which is only as new as the last standings sync
        List<Match> played = matchRepository.findPlayedForTeam(teamId, footballDataConfig.seasonStart(),
                PageRequest.of(0, 5));
        Optional<TeamForm> standing = teamFormRepository.findAll().stream()
                .filter(f -> f.getTeam() != null && f.getTeam().getId().equals(teamId))
                .max(Comparator.comparing(TeamForm::getSeason));

        String last5 = lastFive(played, teamId);
        if (last5 == null && standing.isPresent() && standing.get().getLast5Form() != null
                && !standing.get().getLast5Form().isBlank()) {
            last5 = toSwedish(standing.get().getLast5Form());
        }
        if (last5 == null && standing.isEmpty()) {
            return TeamFormInfo.unknown(team, "Inga sparade matcher eller tabell för laget den här säsongen.");
        }

        String note = null;
        Integer position = null;
        if (standing.isPresent()) {
            TeamForm f = standing.get();
            position = f.getLeaguePosition();
            note = "Tabell: "
                    + f.getWins() + "V " + f.getDraws() + "O " + f.getLosses() + "F, mål " + f.getGoalsScored() + "–"
                    + f.getGoalsConceded() + " på " + f.getMatchesPlayed() + " matcher"
                    + (f.getUpdatedAt() != null ? ", per " + f.getUpdatedAt().toLocalDate() : "") + ".";
        }
        List<String> recent = new ArrayList<>();
        for (int i = played.size() - 1; i >= 0; i--) recent.add(describe(played.get(i), teamId));
        return new TeamFormInfo(team, last5 != null, last5, position, note, "football-data.org", recent);
    }

    /** "VVOFV" from matches newest first, oldest first in the string; null when none has a score. */
    static String lastFive(List<Match> playedNewestFirst, Long teamId) {
        StringBuilder sb = new StringBuilder();
        for (Match m : playedNewestFirst) {
            int[] g = goals(m, teamId);
            if (g == null) continue;
            sb.insert(0, g[0] > g[1] ? 'V' : g[0] == g[1] ? 'O' : 'F');
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** "2026-11-22 hemma mot Leeds United FC 2–1 (V, Premier League)". */
    static String describe(Match m, Long teamId) {
        boolean home = teamId.equals(m.getHomeTeam().getId());
        String opponent = (home ? m.getAwayTeam() : m.getHomeTeam()).getName();
        int[] g = goals(m, teamId);
        String score = g == null ? "resultat saknas"
                : g[0] + "–" + g[1] + " (" + (g[0] > g[1] ? "V" : g[0] == g[1] ? "O" : "F")
                + (m.getLeague() != null ? ", " + m.getLeague().getName() : "") + ")";
        return m.getKickoffTime().toLocalDate() + (home ? " hemma" : " borta") + " mot " + opponent + " " + score;
    }

    /** {own, opponent} goals, or null without a full-time score. */
    private static int[] goals(Match m, Long teamId) {
        var r = m.getResult();
        if (r == null || r.getHomeGoalsTotal() == null || r.getAwayGoalsTotal() == null) return null;
        boolean home = teamId.equals(m.getHomeTeam().getId());
        return home ? new int[]{r.getHomeGoalsTotal(), r.getAwayGoalsTotal()}
                : new int[]{r.getAwayGoalsTotal(), r.getHomeGoalsTotal()};
    }

    @Override
    public boolean newsSourceConfigured() {
        return newsEnabled();
    }

    private JsonNode get(String path, java.util.Map<String, Object> query) {
        JsonNode node = webClient.get().uri(b -> {
                    b.path(path);
                    query.forEach(b::queryParam);
                    return b.build();
                }).retrieve().bodyToMono(JsonNode.class).block(TIMEOUT);
        if (node == null) throw new IllegalStateException("tomt svar");
        if (node.path("errors").size() > 0) throw new IllegalStateException(node.path("errors").toString());
        return node;
    }

    private static Optional<JsonNode> best(JsonNode teams, String name) {
        JsonNode bestNode = null;
        double bestScore = 0;
        for (JsonNode t : teams.path("response")) {
            double score = TeamNameMatcher.similarity(t.path("team").path("name").asText(""), name);
            if (score > bestScore) {
                bestScore = score;
                bestNode = t;
            }
        }
        return bestScore >= TeamNameMatcher.MIN_TEAM_SIMILARITY ? Optional.of(bestNode) : Optional.empty();
    }

    /** API-Football's search takes letters, digits and spaces only. */
    private static String searchTerm(String team) {
        String cleaned = team.replaceAll("[^\\p{L}\\p{N} ]", " ").trim().replaceAll("\\s+", " ");
        String longest = cleaned;
        // Short names like "Hull" work as is; long ones search better on the most distinctive word
        if (cleaned.length() > 20) {
            for (String word : cleaned.split(" ")) if (word.length() > 3) { longest = word; break; }
        }
        return longest;
    }

    private static LocalDate parseDate(String iso) {
        try {
            return iso == null ? null : OffsetDateTime.parse(iso).toLocalDate();
        } catch (Exception e) {
            return null;
        }
    }

    /** football-data form "W,D,L" / "WDL" → "VOF". */
    private static String toSwedish(String form) {
        return form.replace(",", "").replace('W', 'V').replace('D', 'O').replace('L', 'F');
    }
}
