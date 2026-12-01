package com.footballanalyzer.integration.oddsapi;

import com.footballanalyzer.config.OddsApiConfig;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Event;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.OddsResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;

/** Client for The Odds API v4. Decimal odds; the API key is sent as a query parameter (as the API requires). */
@Slf4j
@Component
public class OddsApiClient {

    private final WebClient webClient;
    private final OddsApiConfig config;

    public OddsApiClient(@Qualifier("oddsApiWebClient") WebClient webClient, OddsApiConfig config) {
        this.webClient = webClient;
        this.config = config;
    }

    /**
     * Upcoming events of a sport with odds for the given markets.
     * GET /sports/{sport}/odds?regions=..&markets=h2h,totals&oddsFormat=decimal
     */
    public OddsResponse getOdds(String sportKey, String markets) {
        log.info("Fetching odds for {} ({})", sportKey, markets);
        ResponseEntity<List<Event>> response = webClient.get()
                .uri(b -> b.path("/sports/{sport}/odds")
                        .queryParam("apiKey", config.getApiKey())
                        .queryParam("regions", config.getRegions())
                        .queryParam("markets", markets)
                        .queryParam("oddsFormat", "decimal")
                        .build(sportKey))
                .retrieve()
                .toEntity(new ParameterizedTypeReference<List<Event>>() {})
                .block();
        return toResponse(response == null ? null : response.getBody(), response);
    }

    /**
     * Odds of one event for markets only offered per event (e.g. "btts").
     * GET /sports/{sport}/events/{eventId}/odds
     */
    public OddsResponse getEventOdds(String sportKey, String eventId, String markets) {
        ResponseEntity<Event> response = webClient.get()
                .uri(b -> b.path("/sports/{sport}/events/{event}/odds")
                        .queryParam("apiKey", config.getApiKey())
                        .queryParam("regions", config.getRegions())
                        .queryParam("markets", markets)
                        .queryParam("oddsFormat", "decimal")
                        .build(sportKey, eventId))
                .retrieve()
                .toEntity(Event.class)
                .block();
        Event event = response == null ? null : response.getBody();
        return toResponse(event == null ? List.of() : List.of(event), response);
    }

    private static OddsResponse toResponse(List<Event> events, ResponseEntity<?> response) {
        Integer remaining = null;
        if (response != null) {
            String header = response.getHeaders().getFirst("x-requests-remaining");
            try {
                remaining = header == null ? null : (int) Double.parseDouble(header);
            } catch (NumberFormatException ignored) {
                // Unknown format — quota just isn't reported
            }
        }
        return new OddsResponse(events == null ? List.of() : events, remaining);
    }
}
