package com.footballanalyzer.service;

import com.footballanalyzer.integration.svenskaspel.StryktipsetClient;
import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.DrawResult;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.repository.StryktipsetPayoutRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Backfills finalized draws (closing Svenska Folket, opening odds, net sale,
 * outcomes and payouts) so row-value models can be calibrated and backtested.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StryktipsetHistoryService {

    /** Pause between draws to stay polite towards the Svenska Spel API (2 requests per draw). */
    private static final long DELAY_MS = 300;
    public static final int MAX_COUNT = 300;

    private final StryktipsetClient client;
    private final StryktipsetService stryktipsetService;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetPayoutRepository payoutRepository;

    public record BackfillReport(String product, int latestFinalizedDraw, int requested,
                                 int synced, int alreadyComplete, List<Integer> failed) {}

    /**
     * Sync the latest {@code count} finalized draws, newest first.
     * Draws that already have 13 outcomes and payouts are skipped unless {@code force}.
     */
    public BackfillReport backfill(String product, int count, boolean force) {
        if (count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("count must be between 1 and " + MAX_COUNT);
        }

        DrawResult latest = client.fetchLatestResult(product);
        if (latest == null || latest.getDrawNumber() == null) {
            throw new IllegalStateException("Could not determine latest finalized " + product + " draw");
        }
        int latestNumber = latest.getDrawNumber();

        int synced = 0;
        int skipped = 0;
        List<Integer> failed = new ArrayList<>();

        for (int n = latestNumber; n > latestNumber - count && n > 0; n--) {
            if (!force && isComplete(product, n)) {
                skipped++;
                continue;
            }
            try {
                if (stryktipsetService.syncHistoricalDraw(product, n)) {
                    synced++;
                } else {
                    failed.add(n);
                }
            } catch (Exception e) {
                log.warn("Backfill of {} draw #{} failed: {}", product, n, e.getMessage());
                failed.add(n);
            }
            sleep();
        }

        log.info("Backfill {}: latest=#{} synced={} alreadyComplete={} failed={}",
                product, latestNumber, synced, skipped, failed);
        return new BackfillReport(product, latestNumber, count, synced, skipped, failed);
    }

    private boolean isComplete(String product, int drawNumber) {
        StryktipsetDraw draw = drawRepository.findByProductAndDrawNumber(product, drawNumber).orElse(null);
        if (draw == null || draw.getNetSale() == null) {
            return false;
        }
        long outcomes = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId()).stream()
                .filter(e -> e.getActualResult() != null)
                .count();
        return outcomes == 13 && !payoutRepository.findByDrawIdOrderByWinDivAsc(draw.getId()).isEmpty();
    }

    private static void sleep() {
        try {
            Thread.sleep(DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
