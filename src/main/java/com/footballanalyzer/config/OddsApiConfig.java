package com.footballanalyzer.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * The Odds API (https://the-odds-api.com, v4). Odds for league matches: 1X2, Over/Under 2.5 and (optionally) BTTS.
 * Quota: every sync costs 1 credit per market per region per league; BTTS costs 1 credit per match.
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "odds-api")
public class OddsApiConfig {
    private String baseUrl = "https://api.the-odds-api.com/v4";
    /** Empty = odds sync is disabled. */
    private String apiKey;
    /** Bookmaker regions, e.g. "eu" or "eu,uk". Each region costs one credit per market. */
    private String regions = "eu";
    /** BTTS is only offered per match (1 credit each), so it is opt-in. */
    private boolean bttsEnabled = false;
    /** football-data competition code → The Odds API sport key. */
    private Map<String, String> sports = new HashMap<>(Map.of(
            "PL", "soccer_epl",
            "ELC", "soccer_efl_champ",
            "BL1", "soccer_germany_bundesliga",
            "SA", "soccer_italy_serie_a",
            "PD", "soccer_spain_la_liga"));

    public boolean isEnabled() {
        return apiKey != null && !apiKey.isBlank();
    }
}
