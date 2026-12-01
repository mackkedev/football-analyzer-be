package com.footballanalyzer.service.agent;

import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.service.rowvalue.RowSelectionService;
import com.footballanalyzer.service.rowvalue.RowValueCalculator;
import com.footballanalyzer.service.rowvalue.RowValueCalculator.Strategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the agent's reduced coupon: single rows picked by the same row engine as "Kupong & rader"
 * (RowValueCalculator). The agent sets the frame (probabilities, spikes, excluded signs, payout floor, strategy),
 * the code picks the rows. Deterministic.
 */
@Service
@RequiredArgsConstructor
public class CouponBuilder {

    /** Spik rule: a spik on a sign below this value ratio (p / streck) needs at least SPIKE_MIN_PROBABILITY. */
    public static final double SPIKE_MIN_VALUE_RATIO = 0.85;
    public static final double SPIKE_MIN_PROBABILITY = 0.60;
    /** Streck floor (fraction) so a sign nobody streckar doesn't give an infinite value ratio. */
    public static final double MIN_STRECK = 0.005;
    static final double FALLBACK_POOL13_FRACTION = 0.25;

    private final RowSelectionService rowSelectionService;
    private final AgentProperties props;

    public enum CouponStrategy {
        /** Highest p × estimated payout: rows that are worth the most on average. */
        VALUE(Strategy.EXPECTED_VALUE),
        /** Highest chance of 13 rätt with nobody else on the row. */
        SOLO(Strategy.SOLO_WIN);

        final Strategy strategy;

        CouponStrategy(Strategy strategy) {
            this.strategy = strategy;
        }
    }

    /** spikes[m] = sign index 0-2 or -1; excluded[m][c] = no row carries sign c in match m. */
    public record Frame(int[] spikes, boolean[][] excluded, long payoutFloor, CouponStrategy strategy) {}

    public record Row(String signs, double probability, long estPayout, double aloneChance) {}

    /** signCounts[m][c] = rows with sign c in match m. */
    public record Coupon(List<Row> rows, double probabilityOf13, double soloProbabilityOf13, double expectedReturn,
                         long minPayout, long maxPayout, int[][] signCounts, long netSale, double pool13Fraction,
                         String netSaleSource, List<String> notes) {
        public int cost() {
            return rows.size();
        }
    }

    public static boolean spikeAllowed(double probability, double streck) {
        return !(probability / Math.max(streck, MIN_STRECK) < SPIKE_MIN_VALUE_RATIO && probability < SPIKE_MIN_PROBABILITY);
    }

    /** probabilities and streck: 13 × 3 fractions (normalised here). */
    public Coupon build(StryktipsetDraw draw, double[][] probabilities, double[][] streck, Frame frame, int maxRows) {
        List<String> notes = new ArrayList<>();
        long netSale;
        double fraction;
        String source;
        try {
            // The example round has no turnover history of its own: use the real product's
            String historyProduct = TipsProduct.base(draw.getProduct());
            RowSelectionService.PoolEstimate estimate = rowSelectionService.estimatePool(historyProduct, draw, null);
            netSale = estimate.netSale();
            fraction = estimate.pool13Fraction();
            source = estimate.netSaleSource();
            notes.addAll(estimate.notes());
        } catch (IllegalArgumentException e) {
            netSale = props.product(draw.getProduct()).getDefaultNetSaleSek();
            fraction = FALLBACK_POOL13_FRACTION;
            source = "standardvärde (ingen omsättningshistorik)";
            notes.add("Omsättningen är okänd – räknar med " + netSale + " kr och 13-rättspotten " + fraction + ".");
        }
        Coupon c = compute(probabilities, streck, netSale, fraction, frame, maxRows);
        notes.addAll(c.notes());
        return new Coupon(c.rows(), c.probabilityOf13(), c.soloProbabilityOf13(), c.expectedReturn(), c.minPayout(),
                c.maxPayout(), c.signCounts(), netSale, fraction, source, notes);
    }

    /** The row selection itself, without database access. */
    static Coupon compute(double[][] probabilities, double[][] streck, long netSale, double pool13Fraction,
                          Frame frame, int maxRows) {
        if (maxRows < 1) throw new IllegalArgumentException("Antal rader måste vara minst 1.");
        double[][] p = RowValueCalculator.normalise(probabilities);
        RowValueCalculator calc = new RowValueCalculator(p, RowValueCalculator.normalise(streck), netSale,
                pool13Fraction * netSale, frame.spikes(), frame.excluded());
        int[] selected = calc.topRows(maxRows, frame.strategy().strategy, frame.payoutFloor());

        List<Row> rows = new ArrayList<>(selected.length);
        int[][] counts = new int[RowValueCalculator.MATCHES][3];
        double p13 = 0, solo = 0, expected = 0;
        long min = Long.MAX_VALUE, max = 0;
        for (int row : selected) {
            double prob = calc.probability(row);
            long payout = Math.round(calc.expectedPayout13(row));
            double alone = calc.aloneChance(row);
            rows.add(new Row(RowValueCalculator.format(row), prob, payout, alone));
            p13 += prob; // distinct rows are disjoint outcomes
            solo += prob * alone;
            expected += prob * payout;
            min = Math.min(min, payout);
            max = Math.max(max, payout);
            for (int m = 0; m < RowValueCalculator.MATCHES; m++) counts[m][RowValueCalculator.outcome(row, m)]++;
        }
        List<String> notes = new ArrayList<>();
        if (selected.length < maxRows) {
            notes.add("Bara " + selected.length + " rader når utdelningsgolvet " + frame.payoutFloor()
                    + " kr med den här ramen. Sänk golvet eller ta bort spikar/rödmarkeringar för fler rader.");
        }
        return new Coupon(rows, p13, solo, expected, selected.length == 0 ? 0 : min, max, counts, netSale,
                pool13Fraction, null, notes);
    }
}
