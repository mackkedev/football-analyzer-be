package com.footballanalyzer.service.rowvalue;

import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.model.entity.StryktipsetPayout;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.repository.StryktipsetPayoutRepository;
import com.footballanalyzer.service.rowvalue.RowValueCalculator.Strategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Live row selection for the current draw: every row whose estimated 13-rätt payout is at least
 * {@code minPayout13}, keeping the {@code rows} most likely of them.
 */
@Service
@RequiredArgsConstructor
public class RowSelectionService {

    public static final int MAX_ROWS = 10_000;
    /** Number of recent finalized draws used to estimate final net sale and the 13-rätt pool share. */
    private static final int HISTORY_DRAWS = 10;
    /** Fewest same-slot (midweek/weekend) draws needed before the turnover median uses only those. */
    private static final int MIN_SAME_SLOT_DRAWS = 3;
    /** Used only when no payout history exists for the product. */
    private static final double FALLBACK_POOL13_FRACTION = 0.25;
    /** Largest move the AI may make on any outcome probability, in absolute terms (±10 percentage points). */
    public static final double AI_MAX_SHIFT = 0.10;
    public static final double DEFAULT_AI_WEIGHT = 0.25;
    /** How far above the user's minimum a varied calculation may place its payout floor, per unit of variation. */
    private static final double FLOOR_SPREAD = 5.0;

    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetPayoutRepository payoutRepository;

    // ---------- Response types ----------

    /**
     * probability = chance of 13 rätt with the probabilities used for selection (incl. the user's own %);
     * modelProbability = the same row under the model (odds + AI) only.
     * aloneChance = chance that nobody else has the row, i.e. that it is the only winner if it is 13 rätt (e^−N·q);
     * soloProbability = probability × aloneChance: the chance the row becomes 13 rätt with nobody else on it.
     * expectedOtherWinners = how many of the public's rows are expected to be exactly this row (N·q).
     */
    public record RowSuggestion(String row, double probability, double modelProbability, long estimatedPayout13,
                                double aloneChance, double soloProbability, double expectedOtherWinners) {
        public RowSuggestion(String row, double probability, double modelProbability, long estimatedPayout13) {
            this(row, probability, modelProbability, estimatedPayout13, 0, 0, 0);
        }
    }

    /**
     * How rows are picked. LIKELY = the most likely rows (the original behaviour);
     * SOLO = the rows with the highest chance of being the only 13-rätt winner;
     * VALUE = the highest probability × estimated payout (what the Stryktipset agent builds its coupon with).
     */
    public enum Mode {
        LIKELY, SOLO, VALUE;

        public static Mode parse(String value) {
            if (value == null || value.isBlank()) return LIKELY;
            return switch (value.trim().toUpperCase()) {
                case "LIKELY" -> LIKELY;
                case "SOLO", "ALONE", "ENSAM" -> SOLO;
                case "VALUE", "VARDE", "VÄRDE" -> VALUE;
                default -> throw new IllegalArgumentException("mode must be 'likely', 'solo' or 'value', got: " + value);
            };
        }

        Strategy strategy() {
            return switch (this) {
                case SOLO -> Strategy.SOLO_WIN;
                case VALUE -> Strategy.EXPECTED_VALUE;
                default -> Strategy.MOST_LIKELY;
            };
        }
    }

    /**
     * Per-match view. Index 0/1/2 = sign 1/X/2.
     * probability = what the selection used; modelProbability = odds + AI before the user's own %.
     * valueRatio = probability / public share; above 1 means the sign is understreckad.
     * timesInSelection = how many of the selected rows use each sign.
     */
    public record MatchValue(int eventNumber, String homeTeam, String awayTeam,
                             double[] probability, double[] modelProbability, boolean custom,
                             double[] oddsProbability, double[] aiProbability,
                             double[] publicShare, double[] valueRatio, int[] timesInSelection,
                             String aiReasoning, List<String> aiFactors,
                             List<String> aiValueSigns, String aiValueNote) {}

    public record RowSelection(String product, int drawNumber, String drawState, LocalDateTime regCloseTime,
                               int rowsRequested, int rowsReturned, long minPayout13,
                               long netSaleUsed, String netSaleSource, Long currentNetSale,
                               double pool13Fraction, String oddsSource,
                               double aiWeightUsed, LocalDateTime aiUpdatedAt, List<String> aiSources,
                               double probabilityOf13, long lowestEstimatedPayout13, long highestEstimatedPayout13,
                               List<MatchValue> matches, List<RowSuggestion> rows, List<String> notes,
                               double variationUsed, Long seed, long effectiveMinPayout13,
                               String spikes, int spikeCount, double spikesProbability,
                               String customProbabilities, int customCount, double modelProbabilityOf13,
                               String aiModel, Integer aiSearches, String aiBigWinPlan,
                               String mode, double minAloneChance, double soloProbabilityOf13,
                               double averageAloneChance,
                               String excluded, int excludedCount, double excludedProbability) {}

    // ---------- Selection ----------

    @Transactional(readOnly = true)
    public RowSelection select(String product, int rows, long minPayout13, Long netSaleOverride, double aiWeight) {
        return select(product, rows, minPayout13, netSaleOverride, aiWeight, 0, null);
    }

    /**
     * @param variation 0 = always the same (most likely) rows; above 0 draws rows at random, weighted by
     *                  probability, from a larger pool of rows that all reach {@code minPayout13}
     * @param seed      makes a varied selection reproducible (e.g. so the downloaded file matches the shown rows);
     *                  a new random seed is used when null
     */
    @Transactional(readOnly = true)
    public RowSelection select(String product, int rows, long minPayout13, Long netSaleOverride, double aiWeight,
                               double variation, Long seed) {
        return select(product, rows, minPayout13, netSaleOverride, aiWeight, variation, seed, null);
    }

    /**
     * @param spikes 13 characters, one per match: '1', 'X' or '2' locks that sign in every row (spik),
     *               '-' leaves the match free. {@code null} or blank = no spikes.
     */
    @Transactional(readOnly = true)
    public RowSelection select(String product, int rows, long minPayout13, Long netSaleOverride, double aiWeight,
                               double variation, Long seed, String spikes) {
        return select(product, rows, minPayout13, netSaleOverride, aiWeight, variation, seed, spikes, null);
    }

    /**
     * @param customProbabilities the user's own 1/X/2 percentages, 13 entries separated by ';', each
     *                            "p1,pX,p2" (normalised to 100 %) or "-" to keep the model's. They replace the
     *                            odds + AI probabilities for that match in the selection. Payouts are unaffected
     *                            (they depend only on the public), but which rows are chosen changes.
     */
    @Transactional(readOnly = true)
    public RowSelection select(String product, int rows, long minPayout13, Long netSaleOverride, double aiWeight,
                               double variation, Long seed, String spikes, String customProbabilities) {
        return select(product, rows, minPayout13, netSaleOverride, aiWeight, variation, seed, spikes,
                customProbabilities, Mode.LIKELY, 0);
    }

    /**
     * @param mode           LIKELY = most likely rows; SOLO = rows with the highest chance of being the only
     *                       13-rätt winner (chance of 13 rätt × chance that nobody else has the row)
     * @param minAloneChance only rows that would be alone with at least this chance if they hit (0..0.99, 0 = off)
     */
    @Transactional(readOnly = true)
    public RowSelection select(String product, int rows, long minPayout13, Long netSaleOverride, double aiWeight,
                               double variation, Long seed, String spikes, String customProbabilities,
                               Mode mode, double minAloneChance) {
        return select(product, rows, minPayout13, netSaleOverride, aiWeight, variation, seed, spikes,
                customProbabilities, mode, minAloneChance, null);
    }

    /**
     * @param excluded signs the user doesn't believe in (rödmarkerade): 13 entries separated by ';', each the
     *                 excluded signs of that match ("2", "1X") or "-" / empty for none. No selected row carries them.
     *                 At most two per match; a spiked match ignores its exclusions.
     */
    @Transactional(readOnly = true)
    public RowSelection select(String product, int rows, long minPayout13, Long netSaleOverride, double aiWeight,
                               double variation, Long seed, String spikes, String customProbabilities,
                               Mode mode, double minAloneChance, String excluded) {
        if (mode == null) mode = Mode.LIKELY;
        if (minAloneChance < 0 || minAloneChance >= 1) {
            throw new IllegalArgumentException("minAloneChance must be between 0 and 0.99");
        }
        int[] spikeSigns = parseSpikes(spikes);
        boolean[][] excludedSigns = parseExcluded(excluded, spikeSigns);
        parseCustomProbabilities(customProbabilities); // validate early, before any DB work
        if (variation < 0 || variation > 1) {
            throw new IllegalArgumentException("variation must be between 0 and 1");
        }
        long seedUsed = seed != null ? seed : java.util.concurrent.ThreadLocalRandom.current().nextLong(1, 1_000_000_000L);
        if (rows < 1 || rows > MAX_ROWS) {
            throw new IllegalArgumentException("rows must be between 1 and " + MAX_ROWS);
        }
        if (aiWeight < 0 || aiWeight > 1) {
            throw new IllegalArgumentException("aiWeight must be between 0 and 1");
        }
        if (minPayout13 < 0) {
            throw new IllegalArgumentException("minPayout must be >= 0");
        }

        StryktipsetDraw draw = drawRepository.findCurrent(product)
                .orElseThrow(() -> new IllegalArgumentException("No " + TipsProduct.displayName(product)
                        + " draw available. Sync it from the Admin panel first."));
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (events.size() != RowValueCalculator.MATCHES) {
            throw new IllegalArgumentException("Draw #" + draw.getDrawNumber() + " has " + events.size()
                    + " events, expected 13");
        }

        List<String> notes = new ArrayList<>();

        // Odds: current odds when all 13 are present, otherwise opening odds
        boolean allCurrent = events.stream().allMatch(e -> e.getOdds1() != null && e.getOddsX() != null && e.getOdds2() != null);
        boolean allStart = events.stream().allMatch(e -> e.getStartOdds1() != null && e.getStartOddsX() != null && e.getStartOdds2() != null);
        if (!allCurrent && !allStart) {
            throw new IllegalArgumentException("Odds missing for draw #" + draw.getDrawNumber() + ". Sync the draw again.");
        }
        String oddsSource = allCurrent ? "current" : "opening";
        if (!allCurrent) notes.add("Current odds missing — using opening odds.");

        double[][] odds = new double[13][];
        double[][] sf = new double[13][];
        for (int m = 0; m < 13; m++) {
            StryktipsetEvent e = events.get(m);
            odds[m] = allCurrent
                    ? new double[]{d(e.getOdds1()), d(e.getOddsX()), d(e.getOdds2())}
                    : new double[]{d(e.getStartOdds1()), d(e.getStartOddsX()), d(e.getStartOdds2())};
            if (e.getSf1() == null || e.getSfX() == null || e.getSf2() == null) {
                throw new IllegalArgumentException("Svenska Folket missing for match " + (m + 1) + ". Sync the draw again.");
            }
            sf[m] = new double[]{d(e.getSf1()), d(e.getSfX()), d(e.getSf2())};
        }

        // Turnover and the 13-rätt pool share
        PoolEstimate estimate = estimatePool(product, draw, netSaleOverride);
        notes.addAll(estimate.notes());
        long netSale = estimate.netSale();
        String netSaleSource = estimate.netSaleSource();
        Long current = estimate.currentNetSale();
        double fraction = estimate.pool13Fraction();

        // Probabilities: odds, optionally adjusted by the AI's web-researched estimate
        double[][] oddsProbs = RowValueCalculator.probabilitiesFromOdds(odds);
        boolean allAi = events.stream().allMatch(e -> e.getAiProb1() != null && e.getAiProbX() != null && e.getAiProb2() != null);
        double weightUsed = 0;
        double[][] probs = oddsProbs;
        if (aiWeight > 0 && allAi) {
            double[][] aiProbs = new double[13][];
            for (int m = 0; m < 13; m++) {
                StryktipsetEvent e = events.get(m);
                aiProbs[m] = new double[]{d(e.getAiProb1()), d(e.getAiProbX()), d(e.getAiProb2())};
            }
            probs = RowValueCalculator.blend(oddsProbs, aiProbs, aiWeight, AI_MAX_SHIFT);
            weightUsed = aiWeight;
            notes.add(String.format("AI-justerat: %.0f %% AI-vikt, max ±%.0f procentenheter per tecken.",
                    aiWeight * 100, AI_MAX_SHIFT * 100));
        } else if (aiWeight > 0) {
            notes.add("Ingen AI-analys för alla 13 matcher — raderna bygger bara på odds. Kör AI-analysen först.");
        }

        // The user's own % replace the model (odds + AI) for those matches
        double[][] modelProbs = probs;
        double[][] custom = parseCustomProbabilities(customProbabilities, modelProbs);
        int customCount = 0;
        StringBuilder customText = new StringBuilder();
        probs = new double[13][];
        for (int m = 0; m < 13; m++) {
            probs[m] = custom[m] != null ? custom[m] : modelProbs[m];
            if (custom[m] == null) continue;
            customCount++;
            if (customText.length() > 0) customText.append(", ");
            customText.append(String.format("%d: %.0f/%.0f/%.0f", m + 1,
                    custom[m][0] * 100, custom[m][1] * 100, custom[m][2] * 100));
        }
        if (customCount > 0) {
            notes.add(String.format("Egna procent i %d match(er) (%s) ersätter modellens sannolikheter. "
                    + "Utdelningen per rad påverkas inte — den beror bara på folkets streck — men andra rader väljs.",
                    customCount, customText));
        }

        RowValueCalculator calc = new RowValueCalculator(
                probs,
                RowValueCalculator.normalise(sf),
                netSale,
                fraction * netSale,
                spikeSigns,
                excludedSigns);

        // Spikes: every row carries them, so the chance of 13 rätt can never exceed the chance they all land
        int spikeCount = 0;
        double spikesProbability = 1;
        StringBuilder spikeText = new StringBuilder();
        for (int m = 0; m < 13; m++) {
            if (spikeSigns[m] < 0) continue;
            spikeCount++;
            spikesProbability *= probs[m][spikeSigns[m]];
            if (spikeText.length() > 0) spikeText.append(", ");
            spikeText.append(m + 1).append(':').append(RowValueCalculator.SIGNS[spikeSigns[m]]);
        }
        // Rödmarkerade tecken: no row carries them, so 13 rätt also needs none of them to come in
        int excludedCount = 0;
        double excludedProbability = 1;
        StringBuilder excludedText = new StringBuilder();
        long possibleRows = 1;
        for (int m = 0; m < 13; m++) {
            int allowedSigns = spikeSigns[m] >= 0 ? 1 : 3;
            double excludedShare = 0;
            StringBuilder signs = new StringBuilder();
            for (int c = 0; c < 3; c++) {
                if (!excludedSigns[m][c]) continue;
                excludedCount++;
                allowedSigns--;
                excludedShare += probs[m][c];
                signs.append(RowValueCalculator.SIGNS[c]);
            }
            possibleRows *= allowedSigns;
            if (signs.length() == 0) continue;
            excludedProbability *= 1 - excludedShare;
            if (excludedText.length() > 0) excludedText.append(", ");
            excludedText.append(m + 1).append(":ej ").append(signs);
        }
        if (spikeCount > 0) {
            notes.add(String.format("%d spikar (%s): alla rader har dessa tecken. Chans att alla spikar sitter %.1f %%.",
                    spikeCount, spikeText, spikesProbability * 100));
        }
        if (excludedCount > 0) {
            notes.add(String.format("%d rödmarkerade tecken (%s) är bortvalda: ingen rad har dem. Chans att inget av "
                    + "dem går in %.1f %% — det är taket för chansen till 13 rätt%s.",
                    excludedCount, excludedText, excludedProbability * 100,
                    spikeCount > 0 ? String.format(" (tillsammans med spikarna %.1f %%)",
                            spikesProbability * excludedProbability * 100) : ""));
        }
        if (spikeCount > 0 || excludedCount > 0) {
            notes.add(String.format("%,d möjliga rader finns kvar att välja bland.", possibleRows));
            if (possibleRows < rows) {
                notes.add(String.format("Med spikar och bortvalda tecken finns bara %,d möjliga rader — färre än "
                        + "de %d du bad om.", possibleRows, rows));
            }
        }

        int[] selected;
        long effectiveMin = minPayout13;
        if (variation > 0) {
            // Each calculation draws its own payout floor above the user's minimum, so the payout span moves:
            // floor = minPayout × (1 + √u · FLOOR_SPREAD · variation), u ∈ [0,1). √u skews the draw towards the top
            // of the range (median ≈ 71 % of the way up). 25 % → up to 2.25×, 50 % → 3.5×, 100 % → 6×.
            double u = new java.util.Random(seedUsed ^ 0x5DEECE66DL).nextDouble();
            effectiveMin = Math.round(minPayout13 * (1 + Math.sqrt(u) * FLOOR_SPREAD * variation));
            // Pool grows with variation: 0.25 → 1.5× rows, 1.0 → 3× rows
            int pool = (int) Math.min(MAX_ROWS * 3L, Math.ceil(rows * (1 + 2 * variation)));
            selected = calc.variedRows(rows, pool, effectiveMin, seedUsed, mode.strategy(), minAloneChance);
            if (selected.length < rows && effectiveMin > minPayout13) {
                // Floor too high for this draw — fall back to the user's minimum
                effectiveMin = minPayout13;
                selected = calc.variedRows(rows, pool, effectiveMin, seedUsed, mode.strategy(), minAloneChance);
            }
            notes.add(String.format("Variation %.0f %%: lägsta utdelning denna beräkning %,d kr (din gräns %,d kr). "
                    + "%d rader slumpade (viktat efter %s) bland de %d bästa över den nivån. Seed %d.",
                    variation * 100, effectiveMin, minPayout13, selected.length,
                    mode == Mode.SOLO ? "chansen att vara ensam med 13 rätt"
                            : mode == Mode.VALUE ? "chans × beräknad utdelning" : "sannolikhet", pool, seedUsed));
        } else {
            selected = calc.topRows(rows, mode.strategy(), minPayout13, minAloneChance);
        }
        if (mode == Mode.SOLO) {
            notes.add("Läge Ensam med 13: raderna rankas efter chansen att bli 13 rätt OCH att ingen annan har "
                    + "samma rad (chans till 13 rätt × e^−förväntade andra vinnare). Dina egna rader krockar aldrig "
                    + "med varandra, så chanserna kan summeras.");
        }
        if (minAloneChance > 0) {
            notes.add(String.format("Bara rader med minst %.0f %% chans att vara ensam om de går in "
                    + "(högst %.2f förväntade andra vinnare).", minAloneChance * 100, -Math.log(minAloneChance)));
        }

        List<RowSuggestion> suggestions = new ArrayList<>(selected.length);
        double probabilityOf13 = 0, modelProbabilityOf13 = 0, soloProbabilityOf13 = 0;
        long lowest = Long.MAX_VALUE, highest = 0;
        int[][] signCount = new int[13][3];
        for (int row : selected) {
            double p = calc.probability(row);
            double modelP = customCount > 0 ? rowProbability(row, modelProbs) : p;
            long payout = Math.round(calc.expectedPayout13(row));
            double alone = calc.aloneChance(row);
            probabilityOf13 += p; // rows are distinct outcomes, so probabilities add up
            modelProbabilityOf13 += modelP;
            soloProbabilityOf13 += p * alone;
            lowest = Math.min(lowest, payout);
            highest = Math.max(highest, payout);
            suggestions.add(new RowSuggestion(RowValueCalculator.format(row), p, modelP, payout,
                    alone, p * alone, calc.expectedOtherWinners(row)));
            for (int m = 0; m < 13; m++) signCount[m][RowValueCalculator.outcome(row, m)]++;
        }
        if (selected.length < rows) {
            notes.add("Only " + selected.length + " rows reach the payout threshold.");
        }

        double[][] shares = RowValueCalculator.normalise(sf);
        List<MatchValue> matches = new ArrayList<>();
        for (int m = 0; m < 13; m++) {
            StryktipsetEvent e = events.get(m);
            double[] ratio = new double[3];
            for (int c = 0; c < 3; c++) ratio[c] = round(probs[m][c] / shares[m][c], 2);
            double[] ai = e.getAiProb1() == null ? null
                    : roundAll(new double[]{d(e.getAiProb1()), d(e.getAiProbX()), d(e.getAiProb2())}, 3);
            List<String> factors = e.getAiProbFactors() == null ? List.of()
                    : List.of(e.getAiProbFactors().split("\n"));
            matches.add(new MatchValue(e.getEventNumber(), e.getHomeTeam(), e.getAwayTeam(),
                    roundAll(probs[m], 3), roundAll(modelProbs[m], 3), custom[m] != null,
                    roundAll(oddsProbs[m], 3), ai, roundAll(shares[m], 3),
                    ratio, signCount[m], e.getAiProbReasoning(), factors,
                    e.getAiValueSigns() == null || e.getAiValueSigns().isBlank() ? List.of()
                            : List.of(e.getAiValueSigns().split(",")),
                    e.getAiValueNote()));
        }
        List<String> aiSources = draw.getAiProbSources() == null || draw.getAiProbSources().isBlank()
                ? List.of() : List.of(draw.getAiProbSources().split("\n"));

        notes.add("Estimated payouts assume the public's rows are independent across matches; "
                + "the backtest showed rare rows can pay well below the estimate.");

        return new RowSelection(product, draw.getDrawNumber(), draw.getDrawState(), draw.getRegCloseTime(),
                rows, selected.length, minPayout13, netSale, netSaleSource, current,
                round(fraction, 4), oddsSource, weightUsed, draw.getAiProbUpdatedAt(), aiSources, probabilityOf13,
                selected.length > 0 ? lowest : 0, highest, matches, suggestions, notes,
                variation, variation > 0 ? seedUsed : null, effectiveMin,
                formatSpikes(spikeSigns), spikeCount, spikeCount > 0 ? spikesProbability : 1,
                formatCustomProbabilities(custom), customCount, modelProbabilityOf13,
                draw.getAiProbModel(), draw.getAiProbSearches(), draw.getAiBigWinPlan(),
                mode.name().toLowerCase(), minAloneChance, soloProbabilityOf13,
                probabilityOf13 > 0 ? soloProbabilityOf13 / probabilityOf13 : 0,
                formatExcluded(excludedSigns), excludedCount, excludedCount > 0 ? excludedProbability : 1);
    }

    /** Estimated final turnover and the share of it paid to 13 rätt, with notes on how they were estimated. */
    public record PoolEstimate(long netSale, String netSaleSource, Long currentNetSale, double pool13Fraction,
                               List<String> notes) {}

    /**
     * Turnover the 13-rätt pool will be split from (final when the draw is closed, otherwise the larger of the
     * current and the recent median final turnover) and the 13-rätt share from payout history.
     * Throws when no turnover is known.
     */
    @Transactional(readOnly = true)
    public PoolEstimate estimatePool(String product, StryktipsetDraw draw, Long netSaleOverride) {
        List<String> notes = new ArrayList<>();
        List<StryktipsetDraw> history = finalizedHistory(product, draw.getDrawNumber());
        Long current = draw.getNetSale() != null ? draw.getNetSale().longValue() : null;
        long netSale;
        String netSaleSource;
        if (netSaleOverride != null && netSaleOverride > 0) {
            netSale = netSaleOverride;
            netSaleSource = "override";
        } else if (!"Open".equalsIgnoreCase(draw.getDrawState()) && current != null) {
            netSale = current;
            netSaleSource = "final";
        } else {
            // Europatipset runs both midweek and weekend draws with very different turnover,
            // so compare against draws of the same kind
            List<StryktipsetDraw> saleHistory = netSaleHistory(product, draw);
            boolean sameSlot = saleHistory != history;
            long medianFinal = (long) median(saleHistory.stream().map(h -> h.getNetSale().doubleValue()).toList());
            netSale = Math.max(current != null ? current : 0, medianFinal);
            netSaleSource = medianFinal >= (current != null ? current : 0)
                    ? "median final net sale of last " + saleHistory.size()
                        + (sameSlot ? (isMidweek(draw) ? " midweek" : " weekend") : "") + " draws"
                    : "current net sale";
            notes.add("Draw is open: turnover keeps growing until close, so the estimate uses the larger of "
                    + "current net sale and the recent median final net sale. Recalculate close to deadline.");
        }
        if (netSale <= 0) {
            throw new IllegalArgumentException("No net sale known — sync the draw or pass netSale explicitly.");
        }

        double fraction = pool13Fraction(history);
        if (fraction <= 0) {
            fraction = FALLBACK_POOL13_FRACTION;
            notes.add("No payout history — 13-rätt pool share assumed " + FALLBACK_POOL13_FRACTION
                    + ". Run the history backfill for better estimates.");
        }
        return new PoolEstimate(netSale, netSaleSource, current, fraction, notes);
    }

    private static double rowProbability(int row, double[][] probabilities) {
        double p = 1;
        for (int m = 0; m < RowValueCalculator.MATCHES; m++) {
            p *= probabilities[m][RowValueCalculator.outcome(row, m)];
        }
        return p;
    }

    /** Smallest share any sign may get, so no row becomes impossible (0 % would also break the row ranking). */
    static final double MIN_CUSTOM_SHARE = 0.001;

    /** Same as {@link #parseCustomProbabilities(String, double[][])} with blank signs split equally. */
    public static double[][] parseCustomProbabilities(String value) {
        return parseCustomProbabilities(value, null);
    }

    /**
     * "-;-;70,20,10;-;50,,;…" (13 entries, percent) → per match 1/X/2 probabilities summing to 1, or null for the
     * model. A sign left blank (or "-") within an entry is filled automatically: the signs the user set are kept and
     * the rest of the 100 % is split between the blank signs in the model's proportions ({@code modelProbs}, or
     * equally when null). So "50,," with a model of 40/30/30 becomes 50/25/25. Entries without blanks are scaled
     * to 100 % as a whole.
     */
    public static double[][] parseCustomProbabilities(String value, double[][] modelProbs) {
        double[][] out = new double[RowValueCalculator.MATCHES][];
        if (value == null || value.isBlank()) return out;
        String[] parts = value.split(";", -1);
        if (parts.length != RowValueCalculator.MATCHES) {
            throw new IllegalArgumentException("customProbabilities must have 13 entries separated by ';', got "
                    + parts.length);
        }
        for (int m = 0; m < parts.length; m++) {
            String part = parts[m].trim();
            if (part.isEmpty() || part.equals("-")) continue;
            String[] nums = part.split(",", -1);
            if (nums.length != 3) {
                throw new IllegalArgumentException("Match " + (m + 1) + ": egna procent måste vara tre tal (1,X,2)");
            }
            double[] p = new double[3];
            boolean[] auto = new boolean[3];
            int autoCount = 0;
            double sum = 0;
            for (int c = 0; c < 3; c++) {
                String num = nums[c].trim();
                if (num.isEmpty() || num.equals("-")) {
                    auto[c] = true;
                    autoCount++;
                    continue;
                }
                try {
                    p[c] = Double.parseDouble(num);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Match " + (m + 1) + ": ogiltigt tal '" + nums[c] + "'");
                }
                if (!(p[c] >= 0)) {
                    throw new IllegalArgumentException("Match " + (m + 1) + ": procent kan inte vara negativa");
                }
                sum += p[c];
            }
            if (autoCount == 3) continue; // nothing set → keep the model
            if (autoCount == 0) {
                if (sum <= 0) {
                    throw new IllegalArgumentException("Match " + (m + 1) + ": minst ett tecken måste ha procent över 0");
                }
                for (int c = 0; c < 3; c++) p[c] /= sum;
            } else {
                // Locked signs keep their value (capped so the blanks keep at least the floor);
                // the blanks share what is left in the model's proportions
                double lockedMax = 1 - autoCount * MIN_CUSTOM_SHARE;
                double locked = sum / 100;
                double scale = locked > lockedMax ? lockedMax / locked : 1;
                double remainder = 1 - locked * scale;
                double modelSum = 0;
                for (int c = 0; c < 3; c++) {
                    if (auto[c]) modelSum += modelProbs != null ? modelProbs[m][c] : 1;
                }
                for (int c = 0; c < 3; c++) {
                    if (!auto[c]) {
                        p[c] = p[c] / 100 * scale;
                    } else {
                        double w = modelProbs != null ? modelProbs[m][c] : 1;
                        p[c] = modelSum > 0 ? remainder * w / modelSum : remainder / autoCount;
                    }
                }
            }
            double floored = 0;
            for (int c = 0; c < 3; c++) {
                p[c] = Math.max(MIN_CUSTOM_SHARE, p[c]);
                floored += p[c];
            }
            for (int c = 0; c < 3; c++) p[c] /= floored;
            out[m] = p;
        }
        return out;
    }

    private static String formatCustomProbabilities(double[][] custom) {
        if (java.util.Arrays.stream(custom).allMatch(java.util.Objects::isNull)) return null;
        StringBuilder sb = new StringBuilder();
        for (int m = 0; m < custom.length; m++) {
            if (m > 0) sb.append(';');
            if (custom[m] == null) {
                sb.append('-');
            } else {
                sb.append(round(custom[m][0] * 100, 1)).append(',')
                        .append(round(custom[m][1] * 100, 1)).append(',')
                        .append(round(custom[m][2] * 100, 1));
            }
        }
        return sb.toString();
    }

    /**
     * "-;2;1X;-;…" (13 entries) → per match which signs are excluded. At most two per match (one must remain);
     * a spike can't be excluded in its own match, and other exclusions in a spiked match are ignored (the spike
     * already rules them out). {@code null} or blank = nothing excluded.
     */
    public static boolean[][] parseExcluded(String value, int[] spikes) {
        boolean[][] out = new boolean[RowValueCalculator.MATCHES][3];
        if (value == null || value.isBlank()) return out;
        String[] parts = value.split(";", -1);
        if (parts.length != RowValueCalculator.MATCHES) {
            throw new IllegalArgumentException("excluded must have 13 entries separated by ';', got " + parts.length);
        }
        for (int m = 0; m < parts.length; m++) {
            String part = parts[m].trim().toUpperCase();
            if (part.isEmpty() || part.equals("-")) continue;
            int count = 0;
            for (char ch : part.toCharArray()) {
                if (ch == ',' || ch == ' ') continue;
                int sign = "1X2".indexOf(ch);
                if (sign < 0) {
                    throw new IllegalArgumentException("Match " + (m + 1) + ": ogiltigt bortvalt tecken '" + ch
                            + "' — använd 1, X eller 2");
                }
                if (spikes != null && spikes[m] == sign) {
                    throw new IllegalArgumentException("Match " + (m + 1) + ": " + ch
                            + " är både spikat och rödmarkerat");
                }
                if (!out[m][sign]) count++;
                out[m][sign] = true;
            }
            if (count == 3) {
                throw new IllegalArgumentException("Match " + (m + 1) + ": alla tre tecken kan inte vara rödmarkerade");
            }
            if (spikes != null && spikes[m] >= 0) {
                out[m] = new boolean[3]; // the spike already decides this match
            }
        }
        return out;
    }

    private static String formatExcluded(boolean[][] excluded) {
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        for (int m = 0; m < excluded.length; m++) {
            if (m > 0) sb.append(';');
            StringBuilder signs = new StringBuilder();
            for (int c = 0; c < 3; c++) if (excluded[m][c]) signs.append(RowValueCalculator.SIGNS[c]);
            any |= signs.length() > 0;
            sb.append(signs.length() > 0 ? signs : "-");
        }
        return any ? sb.toString() : null;
    }

    /** "1--X---2-----" → outcome index per match, −1 = free. */
    public static int[] parseSpikes(String spikes) {
        int[] out = new int[RowValueCalculator.MATCHES];
        java.util.Arrays.fill(out, -1);
        if (spikes == null || spikes.isBlank()) return out;
        String s = spikes.trim().toUpperCase();
        if (s.length() != RowValueCalculator.MATCHES) {
            throw new IllegalArgumentException("spikes must be 13 characters (1, X, 2 or -), got: " + spikes);
        }
        for (int m = 0; m < RowValueCalculator.MATCHES; m++) {
            char c = s.charAt(m);
            if (c == '-') continue;
            int sign = "1X2".indexOf(c);
            if (sign < 0) {
                throw new IllegalArgumentException("Invalid spike '" + c + "' for match " + (m + 1) + " — use 1, X, 2 or -");
            }
            out[m] = sign;
        }
        return out;
    }

    private static String formatSpikes(int[] spikes) {
        StringBuilder sb = new StringBuilder();
        for (int s : spikes) sb.append(s < 0 ? '-' : RowValueCalculator.SIGNS[s]);
        return sb.toString();
    }

    /**
     * Svenska Spel "egna rader" text format: product name on the first line,
     * then one row per line as {@code E,1,X,2,...}.
     */
    public String toSvenskaSpelFile(RowSelection selection) {
        StringBuilder sb = new StringBuilder();
        sb.append(TipsProduct.displayName(selection.product())).append("\r\n");
        for (RowSuggestion r : selection.rows()) {
            sb.append('E');
            for (char c : r.row().toCharArray()) sb.append(',').append(c);
            sb.append("\r\n");
        }
        return sb.toString();
    }

    // ---------- Helpers ----------

    private List<StryktipsetDraw> finalizedHistory(String product, int currentDrawNumber) {
        return finalizedDraws(product, currentDrawNumber)
                .limit(HISTORY_DRAWS)
                .toList();
    }

    /**
     * Finalized draws to take the turnover median from: only draws in the same slot (midweek or
     * weekend) as the current one when there are enough of them, otherwise the plain history.
     * Returns the plain {@link #finalizedHistory} instance itself when falling back.
     */
    private List<StryktipsetDraw> netSaleHistory(String product, StryktipsetDraw draw) {
        List<StryktipsetDraw> all = finalizedHistory(product, draw.getDrawNumber());
        if (draw.getRegCloseTime() == null) return all;
        boolean midweek = isMidweek(draw);
        List<StryktipsetDraw> same = finalizedDraws(product, draw.getDrawNumber())
                .filter(h -> h.getRegCloseTime() != null && isMidweek(h) == midweek)
                .limit(HISTORY_DRAWS)
                .toList();
        return same.size() >= MIN_SAME_SLOT_DRAWS ? same : all;
    }

    private java.util.stream.Stream<StryktipsetDraw> finalizedDraws(String product, int currentDrawNumber) {
        return drawRepository.findAllByProductOrderByDrawNumberDesc(product).stream()
                .filter(h -> h.getDrawNumber() < currentDrawNumber)
                .filter(h -> !"Open".equalsIgnoreCase(h.getDrawState()))
                .filter(h -> h.getNetSale() != null && h.getNetSale().signum() > 0);
    }

    /** Tuesday–Thursday close = midweek draw (e.g. Champions League Europatipset); the rest count as weekend. */
    static boolean isMidweek(StryktipsetDraw draw) {
        if (draw.getRegCloseTime() == null) return false;
        return switch (draw.getRegCloseTime().getDayOfWeek()) {
            case TUESDAY, WEDNESDAY, THURSDAY -> true;
            default -> false;
        };
    }

    private double pool13Fraction(List<StryktipsetDraw> history) {
        List<Double> fractions = new ArrayList<>();
        for (StryktipsetDraw h : history) {
            for (StryktipsetPayout p : payoutRepository.findByDrawIdOrderByWinDivAsc(h.getId())) {
                if (p.getWinDiv() == 0 && p.getWinners() > 0) {
                    fractions.add(p.getWinners() * p.getAmount().doubleValue() / h.getNetSale().doubleValue());
                }
            }
        }
        return median(fractions);
    }

    private static double d(BigDecimal v) {
        return v.doubleValue();
    }

    private static double median(List<Double> values) {
        if (values.isEmpty()) return 0;
        double[] v = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        int mid = v.length / 2;
        return v.length % 2 == 1 ? v[mid] : (v[mid - 1] + v[mid]) / 2.0;
    }

    private static double round(double value, int decimals) {
        double f = Math.pow(10, decimals);
        return Math.round(value * f) / f;
    }

    private static double[] roundAll(double[] values, int decimals) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) out[i] = round(values[i], decimals);
        return out;
    }
}
