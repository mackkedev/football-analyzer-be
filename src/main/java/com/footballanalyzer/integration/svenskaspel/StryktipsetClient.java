package com.footballanalyzer.integration.svenskaspel;

import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.Draw;
import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.DrawResult;
import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.DrawsResponse;
import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.ResultResponse;
import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.SingleDrawResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

@Slf4j
@Component
public class StryktipsetClient {

    private final WebClient webClient;

    public StryktipsetClient(@Qualifier("svenskaSpelWebClient") WebClient webClient) {
        this.webClient = webClient;
    }

    /**
     * Fetch current draws for a Svenska Spel pool product (stryktipset, europatipset).
     * Endpoint: GET /draw/1/{product}/draws
     */
    public DrawsResponse fetchDraws(String product) {
        log.info("Fetching {} draws from Svenska Spel API", product);

        try {
            DrawsResponse response = webClient.get()
                    .uri("/draw/1/{product}/draws", product)
                    .retrieve()
                    .bodyToMono(DrawsResponse.class)
                    .block();

            if (response != null && response.getDraws() != null) {
                log.info("Fetched {} {} draws", response.getDraws().size(), product);
            }
            return response;
        } catch (Exception e) {
            log.error("Failed to fetch {} draws from Svenska Spel", product, e);
            return null;
        }
    }

    /**
     * Fetch a single (possibly historical) draw including its events, closing
     * Svenska Folket distribution, opening odds and final net sale.
     * Endpoint: GET /draw/1/{product}/draws/{drawNumber}
     */
    public Draw fetchDraw(String product, int drawNumber) {
        try {
            SingleDrawResponse response = webClient.get()
                    .uri("/draw/1/{product}/draws/{drawNumber}", product, drawNumber)
                    .retrieve()
                    .bodyToMono(SingleDrawResponse.class)
                    .block();
            return response != null ? response.getDraw() : null;
        } catch (Exception e) {
            log.warn("Failed to fetch {} draw #{}: {}", product, drawNumber, e.getMessage());
            return null;
        }
    }

    /**
     * Fetch the result (outcomes + payout per prize tier) of a finalized draw.
     * Endpoint: GET /draw/1/{product}/draws/{drawNumber}/result
     */
    public DrawResult fetchResult(String product, int drawNumber) {
        return fetchResultFromUri("/draw/1/{product}/draws/{drawNumber}/result", product, drawNumber);
    }

    /**
     * Fetch the result of the most recently finalized draw.
     * Endpoint: GET /draw/1/{product}/draws/result
     */
    public DrawResult fetchLatestResult(String product) {
        return fetchResultFromUri("/draw/1/{product}/draws/result", product);
    }

    private DrawResult fetchResultFromUri(String uri, Object... vars) {
        try {
            ResultResponse response = webClient.get()
                    .uri(uri, vars)
                    .retrieve()
                    .bodyToMono(ResultResponse.class)
                    .block();
            return response != null ? response.getResult() : null;
        } catch (Exception e) {
            log.warn("Failed to fetch result {} {}: {}", uri, java.util.Arrays.toString(vars), e.getMessage());
            return null;
        }
    }
}
