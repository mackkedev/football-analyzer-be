package com.footballanalyzer.integration.oddsapi.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.List;

/** Response shapes of The Odds API v4 (/sports/{sport}/odds and /sports/{sport}/events/{id}/odds). */
public class OddsApiDtos {

    @Data @NoArgsConstructor @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Event {
        private String id;
        @JsonProperty("sport_key")
        private String sportKey;
        @JsonProperty("commence_time")
        private OffsetDateTime commenceTime;
        @JsonProperty("home_team")
        private String homeTeam;
        @JsonProperty("away_team")
        private String awayTeam;
        private List<Bookmaker> bookmakers;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Bookmaker {
        private String key;
        private String title;
        private List<Market> markets;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Market {
        /** "h2h", "totals" or "btts". */
        private String key;
        private List<Outcome> outcomes;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Outcome {
        /** h2h: team name or "Draw"; totals: "Over"/"Under"; btts: "Yes"/"No". */
        private String name;
        private Double price;
        /** totals: the goal line, e.g. 2.5. */
        private Double point;
    }

    /** Events plus the quota left after the call (x-requests-remaining header). */
    public record OddsResponse(List<Event> events, Integer requestsRemaining) {}
}
