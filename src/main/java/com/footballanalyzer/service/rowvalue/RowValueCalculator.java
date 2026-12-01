package com.footballanalyzer.service.rowvalue;

import java.util.Arrays;
import java.util.PriorityQueue;

/**
 * Scores every possible 13-match 1X2 row (3^13 = 1 594 323 rows).
 *
 * <p>Row encoding: a row is an int index where base-3 digit {@code m} (match 0 = least
 * significant) is the outcome of match {@code m}: 0 = "1", 1 = "X", 2 = "2".
 *
 * <p>Per row we know
 * <ul>
 *   <li>{@code p}  – probability the row is 13 rätt (product of per-match probabilities, from odds)</li>
 *   <li>{@code q}  – share of the public's rows that are exactly this row (product of Svenska Folket shares)</li>
 * </ul>
 * With {@code N} rows sold, the number of <em>other</em> winners is ~ Poisson(λ = N·q), so the expected
 * 13-rätt payout given that our row wins is {@code pool13 · E[1/(1+W)] = pool13 · (1 − e^−λ) / λ}.
 * Expected value of the 13-rätt tier per 1 kr row is then {@code p · payout}.
 *
 * <p>Assumes match outcomes are independent and that the public's rows are independent across matches —
 * both are approximations.
 */
public final class RowValueCalculator {

    public static final int MATCHES = 13;
    public static final int ROWS = 1_594_323; // 3^13
    public static final char[] SIGNS = {'1', 'X', '2'};

    private static final int SPLIT = 6;                 // matches 0..5 in the low part
    private static final int LOW = 729;                 // 3^6
    private static final int HIGH = ROWS / LOW;         // 3^7 = 2187

    private final double[] lowP, highP, lowQ, highQ;
    private final double rowsSold;
    private final double pool13;

    /**
     * @param probabilities 13×3 per-match outcome probabilities (each row normalised to 1)
     * @param publicShares  13×3 per-match public shares (each row normalised to 1)
     * @param rowsSold      number of rows sold (net sale / row price)
     * @param pool13        SEK distributed to the 13-rätt tier
     */
    public RowValueCalculator(double[][] probabilities, double[][] publicShares, double rowsSold, double pool13) {
        this(probabilities, publicShares, rowsSold, pool13, null);
    }

    /**
     * @param spikes 13 outcome indices (0 = 1, 1 = X, 2 = 2) or −1 for a free match; every selected row
     *               must carry the spiked sign. Probabilities stay unconditional. {@code null} = no spikes.
     */
    public RowValueCalculator(double[][] probabilities, double[][] publicShares, double rowsSold, double pool13,
                              int[] spikes) {
        this(probabilities, publicShares, rowsSold, pool13, spikes, null);
    }

    /**
     * @param excluded 13×3, {@code true} = the user doesn't believe in that sign: no selected row carries it
     *                 (rödmarkerat). Probabilities stay unconditional, like for spikes. {@code null} = none.
     */
    public RowValueCalculator(double[][] probabilities, double[][] publicShares, double rowsSold, double pool13,
                              int[] spikes, boolean[][] excluded) {
        validate(probabilities, "probabilities");
        validate(publicShares, "publicShares");
        this.rowsSold = rowsSold;
        this.pool13 = pool13;
        // Products over 13 matches = (product over matches 0..5) × (product over matches 6..12)
        this.lowP = partialProducts(probabilities, 0, SPLIT, LOW);
        this.highP = partialProducts(probabilities, SPLIT, MATCHES, HIGH);
        this.lowQ = partialProducts(publicShares, 0, SPLIT, LOW);
        this.highQ = partialProducts(publicShares, SPLIT, MATCHES, HIGH);
        if (spikes != null && spikes.length != MATCHES) {
            throw new IllegalArgumentException("spikes must have 13 entries");
        }
        if (excluded != null && excluded.length != MATCHES) {
            throw new IllegalArgumentException("excluded must have 13 entries");
        }
        this.lowAllowed = allowed(spikes, excluded, 0, SPLIT, LOW);
        this.highAllowed = allowed(spikes, excluded, SPLIT, MATCHES, HIGH);
    }

    private final boolean[] lowAllowed, highAllowed;

    /** True when {@code row} carries every spiked sign and no excluded sign. */
    public boolean matchesSpikes(int row) {
        return lowAllowed[row % LOW] && highAllowed[row / LOW];
    }

    private static boolean[] allowed(int[] spikes, boolean[][] excluded, int from, int to, int size) {
        boolean[] out = new boolean[size];
        for (int idx = 0; idx < size; idx++) {
            boolean ok = true;
            int rest = idx;
            for (int m = from; m < to; m++) {
                int sign = rest % 3;
                rest /= 3;
                if ((spikes != null && spikes[m] >= 0 && spikes[m] != sign)
                        || (excluded != null && excluded[m] != null && excluded[m][sign])) {
                    ok = false;
                    break;
                }
            }
            out[idx] = ok;
        }
        return out;
    }

    // ---------- Per-row values ----------

    public double probability(int row) {
        return lowP[row % LOW] * highP[row / LOW];
    }

    public double publicShare(int row) {
        return lowQ[row % LOW] * highQ[row / LOW];
    }

    /** Expected 13-rätt payout (SEK) for this row, given that it wins. */
    public double expectedPayout13(int row) {
        return payoutForPublicShare(publicShare(row));
    }

    /** Expected 13-rätt return per 1 kr row (probability × expected payout). */
    public double expectedValue13(int row) {
        return probability(row) * expectedPayout13(row);
    }

    /** Expected number of <em>other</em> rows that are exactly this row: λ = N·q. */
    public double expectedOtherWinners(int row) {
        return rowsSold * publicShare(row);
    }

    /**
     * Chance that nobody else has this row, i.e. that we are alone if it becomes 13 rätt: P(W = 0) = e^−λ.
     * Our own other rows never collide with it (they are different rows).
     */
    public double aloneChance(int row) {
        return Math.exp(-expectedOtherWinners(row));
    }

    /** Chance that this row becomes 13 rätt <em>and</em> nobody else has it: p · e^−λ. */
    public double soloProbability(int row) {
        return probability(row) * aloneChance(row);
    }

    /**
     * Largest public share a row may have and still keep at least {@code minAloneChance} chance of being alone:
     * e^−N·q ≥ a ⇔ q ≤ −ln(a)/N. A value of 0 or less means no limit.
     */
    double maxPublicShareForAlone(double minAloneChance) {
        if (!(minAloneChance > 0)) return Double.POSITIVE_INFINITY;
        if (minAloneChance >= 1) return 0;
        return -Math.log(minAloneChance) / rowsSold;
    }

    /** Expected 13-rätt payout given the public share of the row: pool13 · (1 − e^−λ)/λ, λ = N·q. */
    public double payoutForPublicShare(double q) {
        double lambda = rowsSold * q;
        double factor = lambda < 1e-9 ? 1.0 : -Math.expm1(-lambda) / lambda;
        return pool13 * factor;
    }

    // ---------- Selection ----------

    public enum Strategy {
        /** Highest expected 13-rätt value (probability × expected payout). */
        EXPECTED_VALUE,
        /** Most likely rows — baseline that resembles a favourites-heavy coupon. */
        MOST_LIKELY,
        /** Highest chance of being the only 13-rätt winner: p · e^−N·q. */
        SOLO_WIN
    }

    private double score(Strategy strategy, double p, double q, double payout) {
        return switch (strategy) {
            case EXPECTED_VALUE -> p * payout;
            case MOST_LIKELY -> p;
            case SOLO_WIN -> p * Math.exp(-rowsSold * q);
        };
    }

    /** The score {@code strategy} ranks a row by. */
    public double rowScore(Strategy strategy, int row) {
        double q = publicShare(row);
        return score(strategy, probability(row), q, payoutForPublicShare(q));
    }

    /**
     * Pick the best {@code n} rows for a strategy, only considering rows whose expected
     * 13-rätt payout is at least {@code minPayout13} SEK. Returned best first.
     */
    public int[] topRows(int n, Strategy strategy, double minPayout13) {
        return topRows(n, strategy, minPayout13, 0);
    }

    /**
     * Same as {@link #topRows(int, Strategy, double)}, but also skips rows whose chance of being the only
     * winner (given 13 rätt) is below {@code minAloneChance} (0 = no limit).
     */
    public int[] topRows(int n, Strategy strategy, double minPayout13, double minAloneChance) {
        double maxQ = maxPublicShareForAlone(minAloneChance);
        if (n < 1 || n > 200_000) {
            throw new IllegalArgumentException("n must be between 1 and 200000");
        }
        // Min-heap of (score, row); keeps the n highest scores
        PriorityQueue<double[]> heap = new PriorityQueue<>(n + 1, (a, b) -> Double.compare(a[0], b[0]));

        for (int high = 0; high < HIGH; high++) {
            if (!highAllowed[high]) continue;
            double hp = highP[high], hq = highQ[high];
            int base = high * LOW;
            for (int low = 0; low < LOW; low++) {
                if (!lowAllowed[low]) continue;
                double p = lowP[low] * hp;
                double q = lowQ[low] * hq;
                if (q > maxQ) continue;
                double payout = payoutForPublicShare(q);
                if (payout < minPayout13) continue;

                double score = score(strategy, p, q, payout);
                if (heap.size() < n) {
                    heap.add(new double[]{score, base + low});
                } else if (score > heap.peek()[0]) {
                    heap.poll();
                    heap.add(new double[]{score, base + low});
                }
            }
        }

        int[] rows = new int[heap.size()];
        for (int i = rows.length - 1; i >= 0; i--) {
            rows[i] = (int) heap.poll()[1];
        }
        return rows;
    }

    /**
     * Varied selection: take the {@code candidatePool} most likely rows whose expected 13-rätt payout is at
     * least {@code minPayout13}, then draw {@code n} of them without replacement, weighted by probability
     * (Gumbel-top-k: key = ln p + Gumbel noise). The same {@code seed} always gives the same rows.
     * With {@code candidatePool <= n} this equals {@link #topRows} with {@link Strategy#MOST_LIKELY}.
     * Returned most likely first.
     */
    public int[] variedRows(int n, int candidatePool, double minPayout13, long seed) {
        return variedRows(n, candidatePool, minPayout13, seed, Strategy.MOST_LIKELY, 0);
    }

    /**
     * Varied selection for any strategy: the {@code candidatePool} best rows by {@code strategy}, then {@code n}
     * of them drawn without replacement, weighted by that strategy's score. Returned best first.
     */
    public int[] variedRows(int n, int candidatePool, double minPayout13, long seed,
                            Strategy strategy, double minAloneChance) {
        int[] candidates = topRows(Math.max(n, candidatePool), strategy, minPayout13, minAloneChance);
        if (candidates.length <= n) {
            return candidates;
        }
        java.util.Random random = new java.util.Random(seed);
        double[] keys = new double[candidates.length];
        Integer[] order = new Integer[candidates.length];
        for (int i = 0; i < candidates.length; i++) {
            double u = random.nextDouble();
            while (u <= 0) u = random.nextDouble();
            keys[i] = Math.log(rowScore(strategy, candidates[i])) - Math.log(-Math.log(u));
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(keys[b], keys[a]));
        return Arrays.stream(order, 0, n)
                .mapToInt(i -> candidates[i])
                .boxed()
                .sorted((a, b) -> Double.compare(rowScore(strategy, b), rowScore(strategy, a)))
                .mapToInt(Integer::intValue)
                .toArray();
    }

    /**
     * Hybrid selection: restrict to the {@code candidatePool} most likely rows, then pick the
     * {@code n} with the highest expected 13-rätt value among them (respecting {@code minPayout13}).
     * Keeps rows close to plausible outcomes while steering away from what the public over-plays.
     * Returned best (highest EV) first.
     */
    public int[] hybridRows(int n, int candidatePool, double minPayout13) {
        if (candidatePool < n) {
            throw new IllegalArgumentException("candidatePool must be >= n");
        }
        int[] candidates = topRows(candidatePool, Strategy.MOST_LIKELY, 0);
        return Arrays.stream(candidates)
                .filter(row -> expectedPayout13(row) >= minPayout13)
                .boxed()
                .sorted((a, b) -> Double.compare(expectedValue13(b), expectedValue13(a)))
                .limit(n)
                .mapToInt(Integer::intValue)
                .toArray();
    }

    // ---------- Row helpers ----------

    /** Outcome index (0 = 1, 1 = X, 2 = 2) of match {@code m} in {@code row}. */
    public static int outcome(int row, int match) {
        for (int i = 0; i < match; i++) row /= 3;
        return row % 3;
    }

    /** Row index from 13 outcome indices. */
    public static int encode(int[] outcomes) {
        if (outcomes.length != MATCHES) throw new IllegalArgumentException("Need 13 outcomes");
        int row = 0;
        for (int m = MATCHES - 1; m >= 0; m--) {
            row = row * 3 + outcomes[m];
        }
        return row;
    }

    /** Number of matches where {@code row} agrees with {@code result}. */
    public static int correct(int row, int result) {
        int hits = 0;
        for (int m = 0; m < MATCHES; m++) {
            if (row % 3 == result % 3) hits++;
            row /= 3;
            result /= 3;
        }
        return hits;
    }

    /** Human readable row, e.g. "1X2 11X 2221 X12". */
    public static String format(int row) {
        StringBuilder sb = new StringBuilder(MATCHES);
        for (int m = 0; m < MATCHES; m++) {
            sb.append(SIGNS[row % 3]);
            row /= 3;
        }
        return sb.toString();
    }

    public static int signIndex(String sign) {
        return switch (sign == null ? "" : sign.trim().toUpperCase()) {
            case "1" -> 0;
            case "X" -> 1;
            case "2" -> 2;
            default -> throw new IllegalArgumentException("Unknown sign: " + sign);
        };
    }

    // ---------- Input helpers ----------

    /** Bookmaker odds → probabilities with the margin removed (1/odds normalised per match). */
    public static double[][] probabilitiesFromOdds(double[][] odds) {
        double[][] p = new double[odds.length][3];
        for (int m = 0; m < odds.length; m++) {
            for (int c = 0; c < 3; c++) {
                if (!(odds[m][c] > 1.0)) throw new IllegalArgumentException("Invalid odds in match " + (m + 1));
                p[m][c] = 1.0 / odds[m][c];
            }
        }
        return normalise(p);
    }

    /**
     * Blends odds-implied probabilities with AI probabilities per match:
     * {@code (1 − weight)·odds + weight·ai}, then each outcome is clamped to within {@code maxShift}
     * of the odds probability and the match is re-normalised.
     *
     * @param weight   0 = odds only, 1 = AI only
     * @param maxShift largest allowed move per outcome, e.g. 0.10 = ±10 percentage points
     */
    public static double[][] blend(double[][] oddsProbabilities, double[][] aiProbabilities,
                                   double weight, double maxShift) {
        if (weight < 0 || weight > 1) throw new IllegalArgumentException("weight must be within 0..1");
        if (maxShift < 0) throw new IllegalArgumentException("maxShift must be >= 0");
        double[][] out = new double[oddsProbabilities.length][3];
        for (int m = 0; m < oddsProbabilities.length; m++) {
            for (int c = 0; c < 3; c++) {
                double odds = oddsProbabilities[m][c];
                double mixed = (1 - weight) * odds + weight * aiProbabilities[m][c];
                out[m][c] = Math.min(odds + maxShift, Math.max(odds - maxShift, mixed));
            }
        }
        return normalise(out);
    }

    /** Normalises each match to sum to 1. A zero share is floored so no row gets public share 0. */
    public static double[][] normalise(double[][] raw) {
        double[][] out = new double[raw.length][3];
        for (int m = 0; m < raw.length; m++) {
            double[] v = Arrays.stream(raw[m]).map(x -> Math.max(x, 0.001)).toArray();
            double sum = v[0] + v[1] + v[2];
            for (int c = 0; c < 3; c++) out[m][c] = v[c] / sum;
        }
        return out;
    }

    private static void validate(double[][] matrix, String name) {
        if (matrix == null || matrix.length != MATCHES) {
            throw new IllegalArgumentException(name + " must have 13 matches");
        }
        for (double[] m : matrix) {
            if (m == null || m.length != 3) throw new IllegalArgumentException(name + " must be 13×3");
        }
    }

    private static double[] partialProducts(double[][] values, int from, int to, int size) {
        double[] out = new double[size];
        for (int idx = 0; idx < size; idx++) {
            double prod = 1.0;
            int rest = idx;
            for (int m = from; m < to; m++) {
                prod *= values[m][rest % 3];
                rest /= 3;
            }
            out[idx] = prod;
        }
        return out;
    }
}
