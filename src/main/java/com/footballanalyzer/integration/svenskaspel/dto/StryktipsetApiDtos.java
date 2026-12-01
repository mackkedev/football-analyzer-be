package com.footballanalyzer.integration.svenskaspel.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import lombok.Data;

import java.util.List;

public class StryktipsetApiDtos {

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DrawsResponse {
        private List<Draw> draws;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Draw {
        @JsonProperty("drawNumber")
        private Integer drawNumber;

        @JsonProperty("drawState")
        private String drawState; // "Open", "Finalized", etc.

        @JsonProperty("regCloseTime")
        private String regCloseTime; // ISO datetime string

        @JsonProperty("drawEvents")
        private List<DrawEvent> drawEvents;

        @JsonProperty("currentNetSale")
        private String currentNetSale; // Swedish decimal, e.g. "998841,00"
    }

    /** Response of GET /draw/1/{product}/draws/{drawNumber} */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SingleDrawResponse {
        private Draw draw;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DrawEvent {
        @JsonProperty("eventNumber")
        private Integer eventNumber;

        @JsonProperty("eventDescription")
        private String eventDescription; // e.g. "Man Utd - Aston V" (fallback when match is missing)

        @JsonProperty("startOdds")
        private Odds startOdds; // opening odds, still present after the draw closes

        @JsonProperty("match")
        private MatchInfo match;

        @JsonProperty("odds")
        private Odds odds;

        @JsonProperty("svenskaFolket")
        private SvenskaFolket svenskaFolket;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MatchInfo {
        @JsonProperty("matchId")
        private Integer matchId;

        // Derived from the "participants" array in the API response
        private String homeTeamName;
        private String awayTeamName;

        // Derived from the nested "league" object in the API response
        private String leagueName;

        @JsonProperty("matchStart")
        private String matchStart; // ISO datetime string

        @JsonProperty("homeTeamResult")
        private Integer homeTeamResult;

        @JsonProperty("awayTeamResult")
        private Integer awayTeamResult;

        @JsonProperty("statusId")
        private Integer statusId;

        @JsonSetter("participants")
        public void setParticipantsFromJson(List<Participant> participants) {
            if (participants != null) {
                for (Participant p : participants) {
                    if ("home".equals(p.getType())) {
                        this.homeTeamName = p.getName();
                    } else if ("away".equals(p.getType())) {
                        this.awayTeamName = p.getName();
                    }
                }
            }
        }

        @JsonSetter("league")
        public void setLeagueFromJson(LeagueRef league) {
            if (league != null) {
                this.leagueName = league.getName();
            }
        }
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Participant {
        @JsonProperty("type")
        private String type; // "home" or "away"

        @JsonProperty("name")
        private String name;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class LeagueRef {
        @JsonProperty("name")
        private String name;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Odds {
        @JsonProperty("one")
        private String one; // e.g. "2,10" (Swedish decimal format)

        @JsonProperty("x")
        private String x;

        @JsonProperty("two")
        private String two;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SvenskaFolket {
        @JsonProperty("one")
        private String one; // e.g. "45" (percentage)

        @JsonProperty("x")
        private String x;

        @JsonProperty("two")
        private String two;
    }

    // ==========================================
    // Result: GET /draw/1/{product}/draws/{drawNumber}/result
    // ==========================================

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ResultResponse {
        private DrawResult result;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DrawResult {
        private Integer drawNumber;
        private Boolean cancelled;
        private String currentNetSale;
        private List<ResultEvent> events;
        private List<Distribution> distribution;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ResultEvent {
        private Integer eventNumber;
        private String outcome; // "1", "X", "2"
        private Boolean cancelled;
        private Score outcomeScore;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Score {
        private Integer home;
        private Integer away;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Distribution {
        private Integer winDiv;   // 0 = 13 rätt, 1 = 12, 2 = 11, 3 = 10
        private Integer winners;
        private String amount;    // payout per winning row, Swedish decimal
        private String name;      // "13 rätt"
    }
}
