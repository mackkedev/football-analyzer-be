package com.footballanalyzer.integration.agent;

import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;

import java.util.List;
import java.util.Optional;

/**
 * Data sources for the Stryktipset agent. The 'mock' profile wires example data (no API keys),
 * the 'live' profile wires Svenska Spel, API-Football and football-data.org.
 */
public final class AgentProviders {

    private AgentProviders() {}

    /** Weekly coupon, streck and results of one product. Rounds are stored as stryktipset_draw / stryktipset_event. */
    public interface StryktipsetProvider {
        /** The round the agent plays this week (13 matches in order), synced into the database. */
        StryktipsetDraw currentRound();

        /** Svenska Folket per match, in percent. */
        List<StreckValue> streck(StryktipsetDraw draw);

        /** Fetches official outcomes and payouts into the database. True when all 13 outcomes are known. */
        boolean fetchResults(StryktipsetDraw draw);

        /** Snapshot source label: SVS or MOCK. */
        String source();

        /** stryktipset_draw.product the rounds are stored under ("stryktipset-mock" for the example round). */
        String product();

        /** The product the agent plays: stryktipset or europatipset. */
        default String key() {
            return TipsProduct.base(product());
        }
    }

    /** 1X2 odds per match. */
    public interface OddsProvider {
        Optional<OddsValue> odds(StryktipsetDraw draw, StryktipsetEvent event);
    }

    /** Injuries, suspensions and form per team. Unknown data comes back with known = false, never guessed. */
    public interface TeamNewsProvider {
        TeamNews news(String team);

        TeamFormInfo form(String team);

        /** false when news() can't know anything (no news source configured), so the agent goes to web search. */
        default boolean newsSourceConfigured() {
            return true;
        }
    }

    public record StreckValue(int eventNumber, double s1, double sX, double s2) {}

    public record OddsValue(double odds1, double oddsX, double odds2, String source) {}

    public record TeamNews(String team, boolean known, List<String> absences, List<String> notes, String source) {
        public static TeamNews unknown(String team, String why) {
            return new TeamNews(team, false, List.of(), List.of(why), "okänd");
        }
    }

    /**
     * last5: most recent last, V = vinst, O = oavgjort, F = förlust. recentMatches: the same matches with date,
     * venue, opponent and score (most recent last), so the agent can weigh who they were played against.
     */
    public record TeamFormInfo(String team, boolean known, String last5, Integer leaguePosition, String note,
                               String source, List<String> recentMatches) {
        public TeamFormInfo(String team, boolean known, String last5, Integer leaguePosition, String note,
                            String source) {
            this(team, known, last5, leaguePosition, note, source, List.of());
        }

        public static TeamFormInfo unknown(String team, String why) {
            return new TeamFormInfo(team, false, null, null, why, "okänd");
        }
    }
}
