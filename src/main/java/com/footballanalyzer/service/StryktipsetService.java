package com.footballanalyzer.service;

import com.footballanalyzer.integration.claude.AIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient;
import com.footballanalyzer.integration.svenskaspel.StryktipsetClient;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.integration.svenskaspel.dto.StryktipsetApiDtos.*;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.model.entity.StryktipsetPayout;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.repository.StryktipsetPayoutRepository;
import com.footballanalyzer.service.rowvalue.RowSelectionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class StryktipsetService {

    private final StryktipsetClient stryktipsetClient;
    private final AIClient claudeAIClient;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetPayoutRepository payoutRepository;
    private final com.footballanalyzer.service.pool.PoolAnalysisMemory poolMemory;

    /**
     * Fetch the current Stryktipset coupon from Svenska Spel and store it.
     */
    @Transactional
    public int syncCoupon(String product) {
        DrawsResponse response = stryktipsetClient.fetchDraws(product);
        if (response == null || response.getDraws() == null || response.getDraws().isEmpty()) {
            log.warn("No {} draws returned from API", product);
            return 0;
        }

        int synced = 0;
        for (Draw apiDraw : response.getDraws()) {
            synced += syncDraw(product, apiDraw);
        }
        return synced;
    }

    /**
     * Sync one historical draw: events (closing Svenska Folket, opening odds, net sale),
     * then outcomes and payout per prize tier. Each draw is its own transaction.
     *
     * @return true if the draw has a complete result (13 outcomes + payouts) afterwards
     */
    @Transactional
    public boolean syncHistoricalDraw(String product, int drawNumber) {
        Draw apiDraw = stryktipsetClient.fetchDraw(product, drawNumber);
        if (apiDraw == null || apiDraw.getDrawNumber() == null) {
            return false;
        }
        syncDraw(product, apiDraw);

        DrawResult result = stryktipsetClient.fetchResult(product, drawNumber);
        if (result == null || Boolean.TRUE.equals(result.getCancelled())) {
            return false;
        }
        return applyResult(product, result);
    }

    private boolean applyResult(String product, DrawResult result) {
        StryktipsetDraw draw = drawRepository.findByProductAndDrawNumber(product, result.getDrawNumber())
                .orElse(null);
        if (draw == null) {
            return false;
        }

        BigDecimal netSale = parseSwedishDecimal(result.getCurrentNetSale());
        if (netSale != null) {
            draw.setNetSale(netSale);
            drawRepository.save(draw);
        }

        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        int outcomes = 0;
        if (result.getEvents() != null) {
            for (ResultEvent re : result.getEvents()) {
                if (re.getOutcome() == null || re.getOutcome().isBlank()) continue;
                for (StryktipsetEvent event : events) {
                    if (event.getEventNumber().equals(re.getEventNumber())) {
                        // Official outcome (also covers cancelled matches settled by lottning)
                        event.setActualResult(re.getOutcome().trim());
                        if (re.getOutcomeScore() != null) {
                            event.setHomeGoals(re.getOutcomeScore().getHome());
                            event.setAwayGoals(re.getOutcomeScore().getAway());
                        }
                        eventRepository.save(event);
                        outcomes++;
                    }
                }
            }
        }

        int tiers = 0;
        if (result.getDistribution() != null) {
            List<StryktipsetPayout> existing = payoutRepository.findByDrawIdOrderByWinDivAsc(draw.getId());
            for (Distribution d : result.getDistribution()) {
                if (d.getWinDiv() == null) continue;
                StryktipsetPayout payout = existing.stream()
                        .filter(p -> p.getWinDiv().equals(d.getWinDiv()))
                        .findFirst()
                        .orElseGet(StryktipsetPayout::new);
                payout.setDraw(draw);
                payout.setWinDiv(d.getWinDiv());
                payout.setName(d.getName() != null ? d.getName() : (13 - d.getWinDiv()) + " rätt");
                payout.setWinners(d.getWinners() != null ? d.getWinners() : 0);
                BigDecimal amount = parseSwedishDecimal(d.getAmount());
                payout.setAmount(amount != null ? amount : BigDecimal.ZERO);
                payoutRepository.save(payout);
                tiers++;
            }
        }

        return outcomes == 13 && tiers > 0;
    }

    private int syncDraw(String product, Draw apiDraw) {
        StryktipsetDraw draw = drawRepository.findByProductAndDrawNumber(product, apiDraw.getDrawNumber())
                .orElseGet(() -> {
                    StryktipsetDraw newDraw = new StryktipsetDraw();
                    newDraw.setProduct(product);
                    newDraw.setDrawNumber(apiDraw.getDrawNumber());
                    return newDraw;
                });

        draw.setDrawState(apiDraw.getDrawState());
        draw.setRegCloseTime(parseDateTime(apiDraw.getRegCloseTime()));
        BigDecimal netSale = parseSwedishDecimal(apiDraw.getCurrentNetSale());
        if (netSale != null) {
            draw.setNetSale(netSale);
        }
        draw = drawRepository.save(draw);

        if (apiDraw.getDrawEvents() == null) {
            return 0;
        }

        int eventCount = 0;
        for (DrawEvent apiEvent : apiDraw.getDrawEvents()) {
            syncEvent(draw, apiEvent);
            eventCount++;
        }

        log.info("Synced {} draw #{} with {} events (state={})", product,
                apiDraw.getDrawNumber(), eventCount, apiDraw.getDrawState());
        return eventCount;
    }

    private void syncEvent(StryktipsetDraw draw, DrawEvent apiEvent) {
        StryktipsetEvent event = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId())
                .stream()
                .filter(e -> e.getEventNumber().equals(apiEvent.getEventNumber()))
                .findFirst()
                .orElseGet(() -> {
                    StryktipsetEvent newEvent = new StryktipsetEvent();
                    newEvent.setDraw(draw);
                    newEvent.setEventNumber(apiEvent.getEventNumber());
                    return newEvent;
                });

        MatchInfo match = apiEvent.getMatch();

        // Fallback team names from "Home - Away" description (home/away columns are NOT NULL)
        String[] described = apiEvent.getEventDescription() != null
                ? apiEvent.getEventDescription().split(" - ", 2) : new String[0];
        if (event.getHomeTeam() == null) {
            event.setHomeTeam(described.length == 2 ? described[0].trim() : "Unknown");
            event.setAwayTeam(described.length == 2 ? described[1].trim() : "Unknown");
        }

        if (match != null) {
            if (match.getHomeTeamName() != null) event.setHomeTeam(match.getHomeTeamName());
            if (match.getAwayTeamName() != null) event.setAwayTeam(match.getAwayTeamName());
            event.setLeagueName(match.getLeagueName());
            event.setKickoffTime(parseDateTime(match.getMatchStart()));

            // Update results if match is finished
            if (match.getHomeTeamResult() != null && match.getAwayTeamResult() != null) {
                event.setHomeGoals(match.getHomeTeamResult());
                event.setAwayGoals(match.getAwayTeamResult());
                if (match.getHomeTeamResult() > match.getAwayTeamResult()) {
                    event.setActualResult("1");
                } else if (match.getHomeTeamResult() < match.getAwayTeamResult()) {
                    event.setActualResult("2");
                } else {
                    event.setActualResult("X");
                }
            }
        }

        // Parse odds (Swedish decimal format: "5,60" → 5.60).
        // Svenska Spel wipes current odds once a draw closes, so only overwrite when present —
        // otherwise the last odds we captured before close would be replaced by null.
        if (apiEvent.getOdds() != null && parseSwedishDecimal(apiEvent.getOdds().getOne()) != null) {
            event.setOdds1(parseSwedishDecimal(apiEvent.getOdds().getOne()));
            event.setOddsX(parseSwedishDecimal(apiEvent.getOdds().getX()));
            event.setOdds2(parseSwedishDecimal(apiEvent.getOdds().getTwo()));
        }

        // Opening odds survive after close — used for backtesting historical draws
        if (apiEvent.getStartOdds() != null) {
            event.setStartOdds1(parseSwedishDecimal(apiEvent.getStartOdds().getOne()));
            event.setStartOddsX(parseSwedishDecimal(apiEvent.getStartOdds().getX()));
            event.setStartOdds2(parseSwedishDecimal(apiEvent.getStartOdds().getTwo()));
        }

        // Parse svenska folket percentages
        if (apiEvent.getSvenskaFolket() != null) {
            event.setSf1(parseSwedishDecimal(apiEvent.getSvenskaFolket().getOne()));
            event.setSfX(parseSwedishDecimal(apiEvent.getSvenskaFolket().getX()));
            event.setSf2(parseSwedishDecimal(apiEvent.getSvenskaFolket().getTwo()));
        }

        eventRepository.save(event);
    }

    /**
     * Generate AI predictions for all 13 matches in the latest open draw.
     */
    @Transactional
    public int generatePredictions(String product) {
        // Latest open draw, falling back to latest draw of any state
        StryktipsetDraw draw = drawRepository.findCurrent(product).orElse(null);
        if (draw == null) {
            log.warn("No {} draws found for prediction", product);
            return 0;
        }

        // Always use all events — regenerates predictions even if they already exist
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (events.isEmpty()) {
            log.warn("No events found for draw #{}", draw.getDrawNumber());
            return 0;
        }

        log.info("Generating AI predictions for {} events in draw #{}", events.size(), draw.getDrawNumber());

        String matchContext = buildMatchContext(draw, events);

        ClaudeAIClient.StryktipsetPredictionsResponse response = claudeAIClient.analyzeStryktipset(matchContext);
        if (response == null || response.getPredictions() == null) {
            log.error("Failed to get Stryktipset predictions from Gemini");
            return 0;
        }

        int predicted = 0;
        for (ClaudeAIClient.StryktipsetPrediction prediction : response.getPredictions()) {
            StryktipsetEvent event = events.stream()
                    .filter(e -> e.getEventNumber().equals(prediction.getEventNumber()))
                    .findFirst()
                    .orElse(null);

            if (event != null) {
                event.setAiPrediction(prediction.getPrediction());
                event.setAiConfidence(prediction.getConfidence() != null
                        ? BigDecimal.valueOf(prediction.getConfidence()) : null);
                event.setAiReasoning(prediction.getReasoning());
                eventRepository.save(event);
                predicted++;
            }
        }

        poolMemory.record(draw, com.footballanalyzer.model.entity.AiPoolAnalysis.PREDICTIONS, events, null);
        log.info("Generated {} predictions for draw #{}", predicted, draw.getDrawNumber());
        return predicted;
    }

    /**
     * Generate a 128kr coupon (7 halvgarderingar) for the latest open draw.
     */
    @Transactional
    public int generateCoupon(String product) {
        return generateCoupon(product, null);
    }

    /**
     * @param spikes 13 characters ('1', 'X', '2' or '-' for free), same format as the row calculation.
     *               Spiked matches are always singles on the user's sign; the AI places the 7 halvgarderingar
     *               among the other matches. At most {@value #COUPON_SINGLES} spikes (the coupon has 6 singles).
     */
    @Transactional
    public int generateCoupon(String product, String spikes) {
        int[] spikeSigns = RowSelectionService.parseSpikes(spikes);
        long spikeCount = java.util.Arrays.stream(spikeSigns).filter(s -> s >= 0).count();
        if (spikeCount > COUPON_SINGLES) {
            throw new IllegalArgumentException("Högst " + COUPON_SINGLES + " spikar — 128 kr-kupongen har "
                    + COUPON_SINGLES + " singlar och 7 halvgarderingar. Du valde " + spikeCount + ".");
        }

        StryktipsetDraw draw = drawRepository.findCurrent(product).orElse(null);
        if (draw == null) {
            log.warn("No {} draws found for coupon generation", product);
            return 0;
        }

        // Always use all events — regenerates the coupon even if one already exists
        List<StryktipsetEvent> allEvents = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (allEvents.isEmpty()) {
            log.warn("No events found for draw #{}", draw.getDrawNumber());
            return 0;
        }
        if (spikeCount > 0 && allEvents.size() != 13) {
            throw new IllegalArgumentException("Draw #" + draw.getDrawNumber() + " has " + allEvents.size()
                    + " events, expected 13 — cannot apply spikes");
        }
        String matchContext = buildCouponContext(draw, allEvents, spikeSigns);

        ClaudeAIClient.StryktipsetCouponResponse response = claudeAIClient.generateStryktipsetCoupon(matchContext);
        if (response == null || response.getPicks() == null) {
            log.error("Failed to get coupon from AI for draw #{}", draw.getDrawNumber());
            return 0;
        }

        // Collect the AI's picks per event
        java.util.Map<Integer, ClaudeAIClient.StryktipsetCouponPick> picks = new java.util.HashMap<>();
        for (ClaudeAIClient.StryktipsetCouponPick pick : response.getPicks()) {
            if (pick.getEventNumber() != null && pick.getSigns() != null && !pick.getSigns().isEmpty()) {
                picks.put(pick.getEventNumber(), pick);
            }
        }

        int saved = 0;
        if (spikeCount == 0) {
            // No spikes: store the AI's coupon as-is (unchanged behaviour)
            for (StryktipsetEvent event : allEvents) {
                ClaudeAIClient.StryktipsetCouponPick pick = picks.get(event.getEventNumber());
                if (pick == null) continue;
                event.setCouponSigns(String.join(",", pick.getSigns()));
                event.setCouponReasoning(pick.getReasoning());
                eventRepository.save(event);
                saved++;
            }
        } else {
            for (CouponLine line : enforceSpikes(allEvents, picks, spikeSigns)) {
                line.event.setCouponSigns(String.join(",", line.signs));
                line.event.setCouponReasoning(line.reasoning);
                eventRepository.save(line.event);
                saved++;
            }
        }

        poolMemory.record(draw, com.footballanalyzer.model.entity.AiPoolAnalysis.COUPON, allEvents, response.getStrategy());
        log.info("Generated 128kr coupon with {} signs for draw #{} (strategy: {})",
                saved, draw.getDrawNumber(), response.getStrategy());
        return saved;
    }

    // ---------- Spikes in the AI coupon ----------

    private static final int COUPON_HALVS = 7;
    private static final int COUPON_SINGLES = 6;
    private static final String AUTO_ADJUSTED = " [Justerad automatiskt för att kupongen ska ha 7 halvgarderingar med dina spikar.]";

    static final class CouponLine {
        final StryktipsetEvent event;
        final boolean spiked;
        List<String> signs;
        String reasoning;

        CouponLine(StryktipsetEvent event, boolean spiked, List<String> signs, String reasoning) {
            this.event = event;
            this.spiked = spiked;
            this.signs = signs;
            this.reasoning = reasoning;
        }
    }

    /**
     * Applies the user's spikes on top of the AI's picks and rebalances to exactly 7 halvgarderingar + 6 singles.
     * Spiked matches are never changed by the rebalancing; among the free matches, the least certain single becomes
     * a halvgardering (adding the best remaining sign by odds% + understreckning) and the most certain halvgardering
     * becomes a single (keeping its more likely sign).
     */
    static List<CouponLine> enforceSpikes(List<StryktipsetEvent> events,
                                           java.util.Map<Integer, ClaudeAIClient.StryktipsetCouponPick> picks,
                                           int[] spikeSigns) {
        List<CouponLine> lines = new java.util.ArrayList<>();
        for (int m = 0; m < events.size(); m++) {
            StryktipsetEvent event = events.get(m);
            ClaudeAIClient.StryktipsetCouponPick pick = picks.get(event.getEventNumber());
            String aiReasoning = pick != null && pick.getReasoning() != null ? pick.getReasoning() : "";
            if (spikeSigns[m] >= 0) {
                String sign = SIGNS[spikeSigns[m]];
                String reasoning = "Spik vald av användaren: " + sign + "."
                        + (aiReasoning.isBlank() ? "" : " AI:ns analys: " + aiReasoning);
                lines.add(new CouponLine(event, true, List.of(sign), reasoning));
            } else {
                List<String> signs = pick == null ? List.of() : validSigns(pick.getSigns());
                String reasoning = aiReasoning;
                if (signs.isEmpty() || signs.size() > 2) {
                    // Missing or helgardering from the AI — fall back to the most likely sign(s)
                    signs = signs.size() > 2 ? bestSigns(event, 2) : bestSigns(event, 1);
                    reasoning = reasoning + AUTO_ADJUSTED;
                }
                lines.add(new CouponLine(event, false, signs, reasoning));
            }
        }

        long halvs = lines.stream().filter(l -> l.signs.size() == 2).count();
        while (halvs < COUPON_HALVS) {
            CouponLine line = lines.stream()
                    .filter(l -> !l.spiked && l.signs.size() == 1)
                    .min(java.util.Comparator.comparingDouble(l -> certainty(l.event)))
                    .orElseThrow();
            String extra = rankSigns(line.event).stream()
                    .filter(s -> !line.signs.contains(s))
                    .findFirst().orElseThrow();
            line.signs = orderSigns(List.of(line.signs.get(0), extra));
            line.reasoning = line.reasoning + AUTO_ADJUSTED;
            halvs++;
        }
        while (halvs > COUPON_HALVS) {
            CouponLine line = lines.stream()
                    .filter(l -> !l.spiked && l.signs.size() == 2)
                    .max(java.util.Comparator.comparingDouble(l -> certainty(l.event)))
                    .orElseThrow();
            double[] p = fairProbabilities(line.event);
            String keep = p[signIdx(line.signs.get(0))] >= p[signIdx(line.signs.get(1))]
                    ? line.signs.get(0) : line.signs.get(1);
            line.signs = List.of(keep);
            line.reasoning = line.reasoning + AUTO_ADJUSTED;
            halvs--;
        }
        return lines;
    }

    private static List<String> validSigns(List<String> raw) {
        return orderSigns(raw.stream()
                .map(s -> s == null ? "" : s.trim().toUpperCase())
                .filter(s -> s.equals("1") || s.equals("X") || s.equals("2"))
                .distinct()
                .toList());
    }

    private static List<String> orderSigns(List<String> signs) {
        return signs.stream().sorted(java.util.Comparator.comparingInt(StryktipsetService::signIdx)).toList();
    }

    private static int signIdx(String sign) {
        return "1X2".indexOf(sign);
    }

    /** Fair (margin-free) probabilities from current odds, falling back to opening odds, then to 1/3 each. */
    private static double[] fairProbabilities(StryktipsetEvent e) {
        if (e.getOdds1() != null && e.getOddsX() != null && e.getOdds2() != null) {
            return marginFreePercent(new double[]{
                    e.getOdds1().doubleValue(), e.getOddsX().doubleValue(), e.getOdds2().doubleValue()});
        }
        if (e.getStartOdds1() != null && e.getStartOddsX() != null && e.getStartOdds2() != null) {
            return marginFreePercent(new double[]{
                    e.getStartOdds1().doubleValue(), e.getStartOddsX().doubleValue(), e.getStartOdds2().doubleValue()});
        }
        return new double[]{100.0 / 3, 100.0 / 3, 100.0 / 3};
    }

    /** How sure the odds are about a match: probability of its most likely sign. */
    private static double certainty(StryktipsetEvent e) {
        double[] p = fairProbabilities(e);
        return Math.max(p[0], Math.max(p[1], p[2]));
    }

    /** Signs ranked by odds% plus understreckning (odds% − folket% when positive). */
    private static List<String> rankSigns(StryktipsetEvent e) {
        double[] p = fairProbabilities(e);
        double[] sf = e.getSf1() != null && e.getSfX() != null && e.getSf2() != null
                ? normalisePercent(new double[]{e.getSf1().doubleValue(), e.getSfX().doubleValue(), e.getSf2().doubleValue()})
                : p;
        Integer[] order = {0, 1, 2};
        java.util.Arrays.sort(order, (a, b) -> Double.compare(
                p[b] + Math.max(0, p[b] - sf[b]), p[a] + Math.max(0, p[a] - sf[a])));
        return java.util.Arrays.stream(order).map(i -> SIGNS[i]).toList();
    }

    private static List<String> bestSigns(StryktipsetEvent e, int n) {
        return orderSigns(rankSigns(e).subList(0, n));
    }

    private String buildCouponContext(StryktipsetDraw draw, List<StryktipsetEvent> events, int[] spikeSigns) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%s Draw #%d — build a 128kr coupon (7 halvgarderingar)\n\n",
                TipsProduct.displayName(draw.getProduct()), draw.getDrawNumber()));

        long spikeCount = java.util.Arrays.stream(spikeSigns).filter(s -> s >= 0).count();
        if (spikeCount > 0) {
            sb.append(String.format("USER SPIKAR: the user has locked %d match(es) as singles (marked below). "
                    + "Use exactly those signs as singles. Place all 7 halvgarderingar among the other %d matches, "
                    + "and pick %d more single(s) among them.\n\n",
                    spikeCount, events.size() - spikeCount, COUPON_SINGLES - spikeCount));
        }

        for (int m = 0; m < events.size(); m++) {
            StryktipsetEvent event = events.get(m);
            sb.append(String.format("Match %d: %s vs %s\n", event.getEventNumber(), event.getHomeTeam(), event.getAwayTeam()));
            if (m < spikeSigns.length && spikeSigns[m] >= 0) {
                sb.append(String.format("  >>> USER SPIK: %s — this match MUST be a single on %s. Do not change it. <<<\n",
                        SIGNS[spikeSigns[m]], SIGNS[spikeSigns[m]]));
            }
            sb.append(String.format("  League: %s\n", event.getLeagueName() != null ? event.getLeagueName() : "Unknown"));
            if (event.getKickoffTime() != null) {
                sb.append(String.format("  Kickoff: %s\n", event.getKickoffTime()));
            }

            if (event.getOdds1() != null && event.getOddsX() != null && event.getOdds2() != null) {
                double[] odds = {
                        event.getOdds1().doubleValue(), event.getOddsX().doubleValue(), event.getOdds2().doubleValue()};
                double[] oddsPct = marginFreePercent(odds);

                sb.append(String.format("  Odds:             1=%.2f   X=%.2f   2=%.2f\n", odds[0], odds[1], odds[2]));
                sb.append(String.format("  Odds %% (fair):    1=%.1f%%  X=%.1f%%  2=%.1f%%\n", oddsPct[0], oddsPct[1], oddsPct[2]));

                if (event.getSf1() != null && event.getSfX() != null && event.getSf2() != null) {
                    double[] sf = normalisePercent(new double[]{
                            event.getSf1().doubleValue(), event.getSfX().doubleValue(), event.getSf2().doubleValue()});
                    sb.append(String.format("  Svenska Folket:   1=%.1f%%  X=%.1f%%  2=%.1f%%\n", sf[0], sf[1], sf[2]));

                    // Streck-diff: odds% − folket%. Positive = UNDERSTRECKAT (value), negative = ÖVERSTRECKAT.
                    sb.append("  Streck (odds−folket):");
                    for (int i = 0; i < 3; i++) {
                        double diff = oddsPct[i] - sf[i];
                        sb.append(String.format("  %s=%+.1f %s", SIGNS[i], diff, streckLabel(diff)));
                    }
                    sb.append("\n");
                }
            }

            if (event.getAiPrediction() != null) {
                sb.append(String.format("  AI prediction: %s (confidence: %.0f%%)\n",
                        event.getAiPrediction(),
                        event.getAiConfidence() != null ? event.getAiConfidence().doubleValue() * 100 : 0));
            }
            sb.append("\n");
        }
        sb.append(poolMemory.lessonsContext(draw.getProduct()));
        return sb.toString();
    }

    private static final String[] SIGNS = {"1", "X", "2"};

    /** Percentage points odds% must differ from folket% to count as under-/överstreckat (matches the frontend). */
    private static final double STRECK_THRESHOLD = 5.0;

    /** Odds → probability in percent with the bookmaker margin removed (sums to 100). */
    private static double[] marginFreePercent(double[] odds) {
        double[] inv = new double[3];
        for (int i = 0; i < 3; i++) inv[i] = odds[i] > 0 ? 1.0 / odds[i] : 0;
        return normalisePercent(inv);
    }

    private static double[] normalisePercent(double[] raw) {
        double total = raw[0] + raw[1] + raw[2];
        if (total <= 0) return new double[]{100.0 / 3, 100.0 / 3, 100.0 / 3};
        return new double[]{raw[0] / total * 100, raw[1] / total * 100, raw[2] / total * 100};
    }

    private static String streckLabel(double diff) {
        if (diff >= 2 * STRECK_THRESHOLD) return "(KRAFTIGT UNDERSTRECKAT)";
        if (diff >= STRECK_THRESHOLD) return "(understreckat)";
        if (diff <= -2 * STRECK_THRESHOLD) return "(KRAFTIGT ÖVERSTRECKAT)";
        if (diff <= -STRECK_THRESHOLD) return "(överstreckat)";
        return "";
    }

    private String buildMatchContext(StryktipsetDraw draw, List<StryktipsetEvent> events) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%s Draw #%d (Registration closes: %s)\n\n",
                TipsProduct.displayName(draw.getProduct()), draw.getDrawNumber(), draw.getRegCloseTime()));

        for (StryktipsetEvent event : events) {
            sb.append(String.format("Match %d: %s vs %s\n", event.getEventNumber(), event.getHomeTeam(), event.getAwayTeam()));
            sb.append(String.format("  League: %s\n", event.getLeagueName() != null ? event.getLeagueName() : "Unknown"));
            if (event.getKickoffTime() != null) {
                sb.append(String.format("  Kickoff: %s\n", event.getKickoffTime()));
            }
            if (event.getOdds1() != null) {
                sb.append(String.format("  Odds: 1=%.2f  X=%.2f  2=%.2f\n",
                        event.getOdds1(), event.getOddsX(), event.getOdds2()));
            }
            if (event.getSf1() != null) {
                sb.append(String.format("  Svenska Folket: 1=%.0f%%  X=%.0f%%  2=%.0f%%\n",
                        event.getSf1(), event.getSfX(), event.getSf2()));
            }
            sb.append("\n");
        }
        sb.append(poolMemory.lessonsContext(draw.getProduct()));
        return sb.toString();
    }

    private BigDecimal parseSwedishDecimal(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return new BigDecimal(value.replace(",", ".").trim());
        } catch (NumberFormatException e) {
            log.warn("Failed to parse Swedish decimal: '{}'", value);
            return null;
        }
    }

    private LocalDateTime parseDateTime(String dateTimeStr) {
        if (dateTimeStr == null || dateTimeStr.isBlank()) return null;
        try {
            return LocalDateTime.parse(dateTimeStr, DateTimeFormatter.ISO_DATE_TIME);
        } catch (Exception e) {
            log.warn("Failed to parse datetime: '{}'", dateTimeStr);
            return null;
        }
    }
}
