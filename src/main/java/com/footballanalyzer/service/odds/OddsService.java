package com.footballanalyzer.service.odds;

import com.footballanalyzer.config.OddsApiConfig;
import com.footballanalyzer.integration.oddsapi.OddsApiClient;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Event;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.OddsResponse;
import com.footballanalyzer.model.entity.League;
import com.footballanalyzer.model.entity.Match;
import com.footballanalyzer.model.entity.MatchOdds;
import com.footballanalyzer.repository.LeagueRepository;
import com.footballanalyzer.repository.MatchOddsRepository;
import com.footballanalyzer.repository.MatchRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Fetches bookmaker odds for upcoming league matches from The Odds API and stores the consensus (median) price
 * per outcome on each match. Events are matched to our fixtures by league, kick-off time and team names.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OddsService {

    /** How far ahead matches get odds. */
    private static final Duration HORIZON = Duration.ofDays(10);
    /** Kick-off times may differ a little between providers (or after a reschedule). */
    private static final Duration KICKOFF_TOLERANCE = Duration.ofHours(36);
    /** BTTS is fetched per match (1 credit each) only for matches this close. */
    private static final Duration BTTS_HORIZON = Duration.ofDays(4);

    private final OddsApiClient client;
    private final OddsApiConfig config;
    private final LeagueRepository leagueRepository;
    private final MatchRepository matchRepository;
    private final MatchOddsRepository oddsRepository;

    public record OddsSyncResult(int leagues, int events, int matched, List<String> unmatched,
                                 int bttsFetched, Integer requestsRemaining, List<String> errors) {}

    @Transactional
    public OddsSyncResult syncOdds() {
        if (!config.isEnabled()) {
            throw new IllegalStateException("ODDS_API_KEY saknas — oddsen kan inte hämtas.");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int leagues = 0, events = 0, matched = 0, btts = 0;
        Integer remaining = null;
        List<String> unmatched = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (League league : leagueRepository.findAll()) {
            String sport = config.getSports().get(league.getApiCompetitionCode());
            if (sport == null) continue;
            leagues++;
            OddsResponse response;
            try {
                response = client.getOdds(sport, "h2h,totals");
            } catch (WebClientResponseException e) {
                // Don't log the exception itself: its message carries the request URI with the API key
                log.error("Odds API error for {}: {}", sport, e.getStatusCode());
                errors.add(league.getName() + ": " + e.getStatusCode());
                continue;
            }
            if (response.requestsRemaining() != null) remaining = response.requestsRemaining();
            events += response.events().size();

            List<Match> fixtures = matchRepository.findWeekendMatchesByLeague(
                    now.minusHours(3), now.plus(HORIZON), league.getId());
            Map<Event, Match> pairs = pair(response.events(), fixtures);
            for (Event e : response.events()) {
                Match m = pairs.get(e);
                if (m == null) {
                    if (e.getCommenceTime() != null
                            && e.getCommenceTime().toLocalDateTime().isBefore(now.plus(HORIZON))) {
                        unmatched.add(league.getName() + ": " + e.getHomeTeam() + " – " + e.getAwayTeam());
                    }
                    continue;
                }
                save(m, e);
                matched++;
            }

            if (config.isBttsEnabled()) {
                for (Map.Entry<Event, Match> p : pairs.entrySet()) {
                    if (p.getValue().getKickoffTime().isAfter(now.plus(BTTS_HORIZON))) continue;
                    try {
                        OddsResponse r = client.getEventOdds(sport, p.getKey().getId(), "btts");
                        if (r.requestsRemaining() != null) remaining = r.requestsRemaining();
                        if (r.events().isEmpty()) continue;
                        OddsAggregator.Prices prices = OddsAggregator.prices(r.events().get(0));
                        oddsRepository.findByMatchId(p.getValue().getId()).ifPresent(o -> {
                            o.setBttsYes(decimal(prices.bttsYes()));
                            o.setBttsNo(decimal(prices.bttsNo()));
                            oddsRepository.save(o);
                        });
                        btts++;
                    } catch (WebClientResponseException e) {
                        log.warn("Odds API BTTS error for event {}: {}", p.getKey().getId(), e.getStatusCode());
                    }
                }
            }
        }
        log.info("Odds sync: {} leagues, {} events, {} matched, {} unmatched, {} BTTS, {} credits left",
                leagues, events, matched, unmatched.size(), btts, remaining);
        return new OddsSyncResult(leagues, events, matched,
                unmatched.size() > 30 ? unmatched.subList(0, 30) : unmatched, btts, remaining, errors);
    }

    /**
     * Pairs events with fixtures: same teams (home ↔ home, away ↔ away) and kick-off within the tolerance. Best
     * scores are paired first and every fixture gets at most one event.
     */
    static Map<Event, Match> pair(List<Event> events, List<Match> fixtures) {
        record Candidate(Event event, Match match, double score) {}
        List<Candidate> candidates = new ArrayList<>();
        for (Event e : events) {
            if (e.getCommenceTime() == null) continue;
            LocalDateTime start = e.getCommenceTime().withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
            for (Match m : fixtures) {
                long minutes = Math.abs(Duration.between(start, m.getKickoffTime()).toMinutes());
                if (minutes > KICKOFF_TOLERANCE.toMinutes()) continue;
                double score = TeamNameMatcher.fixtureScore(e.getHomeTeam(), e.getAwayTeam(),
                        m.getHomeTeam().getName(), m.getAwayTeam().getName());
                if (score < 0) continue;
                // Same kick-off breaks ties between otherwise equal candidates
                candidates.add(new Candidate(e, m, score + (minutes < 90 ? 0.5 : 0)));
            }
        }
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        Map<Event, Match> out = new IdentityHashMap<>();
        Set<Long> used = new HashSet<>();
        for (Candidate c : candidates) {
            if (out.containsKey(c.event()) || used.contains(c.match().getId())) continue;
            out.put(c.event(), c.match());
            used.add(c.match().getId());
        }
        return out;
    }

    private void save(Match match, Event event) {
        OddsAggregator.Prices p = OddsAggregator.prices(event);
        MatchOdds odds = oddsRepository.findByMatchId(match.getId())
                .orElseGet(() -> MatchOdds.builder().match(match).build());
        odds.setProviderEventId(event.getId());
        odds.setHomeWin(decimal(p.home()));
        odds.setDraw(decimal(p.draw()));
        odds.setAwayWin(decimal(p.away()));
        odds.setOver25(decimal(p.over25()));
        odds.setUnder25(decimal(p.under25()));
        odds.setBookmakers(p.bookmakers());
        odds.setUpdatedAt(LocalDateTime.now());
        oddsRepository.save(odds);
    }

    private static BigDecimal decimal(Double v) {
        return v == null ? null : BigDecimal.valueOf(v).setScale(3, RoundingMode.HALF_UP);
    }
}
