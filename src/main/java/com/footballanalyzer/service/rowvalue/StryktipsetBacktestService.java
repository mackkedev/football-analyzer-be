package com.footballanalyzer.service.rowvalue;

import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.model.entity.StryktipsetPayout;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.repository.StryktipsetPayoutRepository;
import com.footballanalyzer.service.rowvalue.RowValueCalculator.Strategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * Replays row-selection strategies on finalized draws and settles them against the
 * actual outcomes and payouts.
 *
 * <p>Probabilities come from <b>opening odds</b> (closing odds are wiped by Svenska Spel after close),
 * public shares from the <b>closing</b> Svenska Folket distribution and turnover from the final net sale.
 * The 13-rätt pool fraction is calibrated leave-one-out (median of the <em>other</em> draws).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StryktipsetBacktestService {

    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetPayoutRepository payoutRepository;

    // ---------- Report types ----------

    /**
     * @param modelExpectedHits13 sum of modelled 13-rätt probabilities of the played rows — how many 13-rätt
     *                            the model expected over the whole backtest (tells how much the result can prove)
     * @param modelReturn13       modelled 13-rätt return (sum of p × expected payout) for comparison with return13
     */
    public record StrategyResult(String strategy, int draws, long rowsPlayed, double cost, double totalReturn,
                                 double roi, double return13, double returnLower,
                                 int hits13, int hits12, int hits11, int hits10,
                                 int drawsWithPayout, double bestDrawReturn,
                                 double modelExpectedHits13, double modelReturn13,
                                 List<Double> actualPayouts13) {}

    public record Calibration(int drawsWithWinners, double medianPredictedOverActual,
                              double shareWithinFactor2, double pool13FractionMedian) {}

    public record DrawResult(int drawNumber, double netSale, String outcomeRow, int winners13,
                             double actual13, double predicted13, double outcomeProbability,
                             Map<String, Double> returns, Map<String, Integer> bestCorrect) {}

    public record BacktestReport(String product, int rowsPerDraw, double minPayout13, int drawsTested,
                                 int drawsSkipped, List<StrategyResult> strategies, Calibration calibration,
                                 List<String> notes, List<DrawResult> draws) {}

    /** Draw with everything a backtest needs, extracted from the DB. */
    private record Sample(StryktipsetDraw draw, double[][] odds, double[][] sf, int outcomeRow,
                          Map<Integer, StryktipsetPayout> payoutByCorrect, double fraction13) {}

    // ---------- Backtest ----------

    @Transactional(readOnly = true)
    public BacktestReport run(String product, int rowsPerDraw, double minPayout13, List<Integer> hybridPools,
                              boolean includeDraws) {
        if (rowsPerDraw < 1 || rowsPerDraw > 10_000) {
            throw new IllegalArgumentException("rows must be between 1 and 10000");
        }
        for (int pool : hybridPools) {
            if (pool < rowsPerDraw || pool > 200_000) {
                throw new IllegalArgumentException("each hybrid candidate pool must be between rows and 200000");
            }
        }

        List<StryktipsetDraw> draws = drawRepository.findAllByProductOrderByDrawNumberDesc(product);
        List<Sample> samples = new ArrayList<>();
        int skipped = 0;
        for (StryktipsetDraw draw : draws) {
            Sample s = toSample(draw);
            if (s == null) skipped++;
            else samples.add(s);
        }
        if (samples.isEmpty()) {
            throw new IllegalStateException("No finalized " + product
                    + " draws with odds, Svenska Folket, net sale and payouts. Run the history backfill first.");
        }

        // Leave-one-out median of the 13-rätt pool fraction (only draws that had 13-rätt winners)
        List<Double> fractions = samples.stream().map(Sample::fraction13).filter(f -> f > 0).toList();
        double globalMedian = median(fractions);

        Map<String, Acc> acc = new LinkedHashMap<>();
        String evName = minPayout13 > 0 ? "EXPECTED_VALUE (min " + (long) minPayout13 + " kr)" : "EXPECTED_VALUE";
        acc.put(evName, new Acc());
        acc.put("MOST_LIKELY", new Acc());
        String likelyMinName = "MOST_LIKELY (min " + (long) minPayout13 + " kr)";
        if (minPayout13 > 0) {
            // Only rows whose estimated 13-rätt payout clears the threshold, most likely first
            acc.put(likelyMinName, new Acc());
        }
        for (int pool : hybridPools) {
            acc.put(hybridName(pool, minPayout13), new Acc());
        }

        List<Double> calibrationRatios = new ArrayList<>();
        List<DrawResult> perDraw = new ArrayList<>();

        for (Sample s : samples) {
            double fraction = leaveOneOutMedian(fractions, s.fraction13(), globalMedian);
            double netSale = s.draw().getNetSale().doubleValue();

            RowValueCalculator calc = new RowValueCalculator(
                    RowValueCalculator.probabilitiesFromOdds(s.odds()),
                    RowValueCalculator.normalise(s.sf()),
                    netSale,
                    fraction * netSale);

            StryktipsetPayout p13 = s.payoutByCorrect().get(13);
            double predicted13 = calc.expectedPayout13(s.outcomeRow());
            if (p13 != null && p13.getWinners() > 0 && p13.getAmount().doubleValue() > 0) {
                calibrationRatios.add(predicted13 / p13.getAmount().doubleValue());
            }

            Map<String, Double> returns = new LinkedHashMap<>();
            Map<String, Integer> bestCorrect = new LinkedHashMap<>();
            settle(calc, calc.topRows(rowsPerDraw, Strategy.EXPECTED_VALUE, minPayout13), s, acc.get(evName), evName, returns, bestCorrect);
            settle(calc, calc.topRows(rowsPerDraw, Strategy.MOST_LIKELY, 0), s, acc.get("MOST_LIKELY"), "MOST_LIKELY", returns, bestCorrect);
            if (minPayout13 > 0) {
                settle(calc, calc.topRows(rowsPerDraw, Strategy.MOST_LIKELY, minPayout13), s,
                        acc.get(likelyMinName), likelyMinName, returns, bestCorrect);
            }
            for (int pool : hybridPools) {
                String name = hybridName(pool, minPayout13);
                settle(calc, calc.hybridRows(rowsPerDraw, pool, minPayout13), s, acc.get(name), name, returns, bestCorrect);
            }

            if (includeDraws) {
                perDraw.add(new DrawResult(
                        s.draw().getDrawNumber(), netSale, RowValueCalculator.format(s.outcomeRow()),
                        p13 != null ? p13.getWinners() : 0,
                        p13 != null ? p13.getAmount().doubleValue() : 0,
                        Math.round(predicted13),
                        calc.probability(s.outcomeRow()),
                        returns, bestCorrect));
            }
        }

        List<StrategyResult> strategyResults = acc.entrySet().stream()
                .map(e -> e.getValue().toResult(e.getKey(), rowsPerDraw))
                .toList();

        Calibration calibration = new Calibration(
                calibrationRatios.size(),
                round(median(calibrationRatios), 3),
                round(calibrationRatios.isEmpty() ? 0 : calibrationRatios.stream()
                        .filter(r -> r >= 0.5 && r <= 2.0).count() / (double) calibrationRatios.size(), 3),
                round(globalMedian, 4));

        List<String> notes = List.of(
                "Probabilities from opening odds (closing odds are not kept by Svenska Spel after close).",
                "Rows are ranked on the 13-rätt tier only; returns include actual 12/11/10-rätt payouts.",
                "Our own rows are assumed not to change the number of winners.",
                "ROI is dominated by rare 13-rätt hits — read it together with hits13 and the number of draws.");

        log.info("Backtest {} rows={} minPayout={} draws={} skipped={}", product, rowsPerDraw, minPayout13,
                samples.size(), skipped);
        return new BacktestReport(product, rowsPerDraw, minPayout13, samples.size(), skipped,
                strategyResults, calibration, notes, perDraw);
    }

    private static String hybridName(int pool, double minPayout13) {
        return "HYBRID (top " + pool + " likely → best EV)"
                + (minPayout13 > 0 ? " min " + (long) minPayout13 + " kr" : "");
    }

    private void settle(RowValueCalculator calc, int[] rows, Sample s, Acc acc, String name,
                        Map<String, Double> returns, Map<String, Integer> bestCorrect) {
        double total = 0, ret13 = 0;
        int best = 0;
        int[] hits = new int[14];
        for (int row : rows) {
            acc.modelHits13 += calc.probability(row);
            acc.modelReturn13 += calc.expectedValue13(row);
            int correct = RowValueCalculator.correct(row, s.outcomeRow());
            best = Math.max(best, correct);
            hits[correct]++;
            StryktipsetPayout payout = s.payoutByCorrect().get(correct);
            if (payout != null) {
                double amount = payout.getAmount().doubleValue();
                total += amount;
                if (correct == 13) {
                    ret13 += amount;
                    acc.payouts13.add(amount);
                }
            }
        }
        acc.add(rows.length, total, ret13, hits);
        returns.put(name, total);
        bestCorrect.put(name, best);
    }

    private Sample toSample(StryktipsetDraw draw) {
        if (draw.getNetSale() == null || draw.getNetSale().signum() <= 0) return null;
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (events.size() != RowValueCalculator.MATCHES) return null;

        double[][] odds = new double[13][];
        double[][] sf = new double[13][];
        int[] outcomes = new int[13];
        for (int m = 0; m < 13; m++) {
            StryktipsetEvent e = events.get(m);
            if (e.getEventNumber() != m + 1 || e.getActualResult() == null) return null;
            BigDecimal o1 = e.getStartOdds1(), oX = e.getStartOddsX(), o2 = e.getStartOdds2();
            if (o1 == null || oX == null || o2 == null) return null;
            if (e.getSf1() == null || e.getSfX() == null || e.getSf2() == null) return null;
            odds[m] = new double[]{o1.doubleValue(), oX.doubleValue(), o2.doubleValue()};
            sf[m] = new double[]{e.getSf1().doubleValue(), e.getSfX().doubleValue(), e.getSf2().doubleValue()};
            try {
                outcomes[m] = RowValueCalculator.signIndex(e.getActualResult());
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        List<StryktipsetPayout> payouts = payoutRepository.findByDrawIdOrderByWinDivAsc(draw.getId());
        if (payouts.isEmpty()) return null;
        Map<Integer, StryktipsetPayout> byCorrect = new HashMap<>();
        for (StryktipsetPayout p : payouts) byCorrect.put(p.correctRequired(), p);

        StryktipsetPayout p13 = byCorrect.get(13);
        double fraction13 = (p13 != null && p13.getWinners() > 0)
                ? p13.getWinners() * p13.getAmount().doubleValue() / draw.getNetSale().doubleValue()
                : 0;

        return new Sample(draw, odds, sf, RowValueCalculator.encode(outcomes), byCorrect, fraction13);
    }

    // ---------- Helpers ----------

    private static final class Acc {
        int draws, drawsWithPayout;
        long rows;
        double total, ret13, best, modelHits13, modelReturn13;
        final int[] hits = new int[14];
        /** Actual payout of every 13-rätt this strategy hit — shows whether the payout threshold held. */
        final List<Double> payouts13 = new ArrayList<>();

        void add(int rowCount, double drawReturn, double drawReturn13, int[] drawHits) {
            draws++;
            rows += rowCount;
            total += drawReturn;
            ret13 += drawReturn13;
            if (drawReturn > 0) drawsWithPayout++;
            best = Math.max(best, drawReturn);
            for (int i = 0; i < hits.length; i++) hits[i] += drawHits[i];
        }

        StrategyResult toResult(String name, int rowsPerDraw) {
            double cost = rows; // 1 kr per row
            return new StrategyResult(name, draws, rows, cost, round(total, 0),
                    round(cost > 0 ? (total - cost) / cost : 0, 4),
                    round(ret13, 0), round(total - ret13, 0),
                    hits[13], hits[12], hits[11], hits[10], drawsWithPayout, round(best, 0),
                    round(modelHits13, 3), round(modelReturn13, 0),
                    payouts13.stream().map(v -> round(v, 0)).sorted(Comparator.reverseOrder()).toList());
        }
    }

    private static double leaveOneOutMedian(List<Double> all, double own, double fallback) {
        if (own <= 0 || all.size() < 2) return fallback;
        List<Double> others = new ArrayList<>(all);
        others.remove(own);
        return median(others);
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
}
