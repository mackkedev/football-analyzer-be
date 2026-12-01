package com.footballanalyzer.service.rowvalue;

import com.footballanalyzer.service.rowvalue.RowValueCalculator.Strategy;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class RowValueCalculatorTest {

    // Europatipset 2624 (Svenska Folket % and odds as synced 2026-11-11)
    private static final double[][] SF = {
            {20, 31, 49}, {84, 11, 5}, {3, 8, 89}, {46, 30, 24}, {81, 14, 5}, {60, 27, 13}, {6, 17, 77},
            {84, 12, 4}, {13, 28, 59}, {29, 30, 41}, {41, 32, 27}, {81, 14, 5}, {43, 33, 24}};
    private static final double[][] ODDS = {
            {4.25, 3.85, 1.89}, {1.24, 6.75, 12.5}, {16, 8, 1.19}, {1.85, 3.35, 4.5}, {1.32, 5, 10},
            {1.49, 4.8, 7}, {10.5, 6.4, 1.3}, {1.2, 7, 19}, {6, 3.8, 1.67}, {4.3, 3.5, 1.86},
            {2, 3.25, 3.95}, {1.32, 5, 10}, {2.55, 3.05, 2.95}};

    private static final double NET_SALE = 5_000_000;
    private static final double POOL13 = 0.364 * NET_SALE;

    private RowValueCalculator calculator() {
        return new RowValueCalculator(RowValueCalculator.probabilitiesFromOdds(ODDS),
                RowValueCalculator.normalise(SF), NET_SALE, POOL13);
    }

    @Test
    void encodeFormatAndCorrectRoundTrip() {
        int[] outcomes = {0, 1, 2, 0, 0, 1, 2, 2, 1, 0, 0, 2, 1};
        int row = RowValueCalculator.encode(outcomes);
        assertEquals("1X211X22X112X", RowValueCalculator.format(row));
        for (int m = 0; m < 13; m++) {
            assertEquals(outcomes[m], RowValueCalculator.outcome(row, m));
        }
        assertEquals(13, RowValueCalculator.correct(row, row));

        int[] twoWrong = outcomes.clone();
        twoWrong[0] = 2;
        twoWrong[12] = 0;
        assertEquals(11, RowValueCalculator.correct(RowValueCalculator.encode(twoWrong), row));
    }

    @Test
    void probabilitiesOverAllRowsSumToOne() {
        RowValueCalculator calc = calculator();
        double sumP = 0, sumQ = 0;
        for (int row = 0; row < RowValueCalculator.ROWS; row++) {
            sumP += calc.probability(row);
            sumQ += calc.publicShare(row);
        }
        assertEquals(1.0, sumP, 1e-9);
        assertEquals(1.0, sumQ, 1e-9);
    }

    @Test
    void rowProbabilityMatchesBruteForceProduct() {
        double[][] p = RowValueCalculator.probabilitiesFromOdds(ODDS);
        RowValueCalculator calc = calculator();
        int[] outcomes = {2, 0, 2, 0, 0, 0, 2, 0, 2, 2, 0, 0, 0};
        double expected = 1;
        for (int m = 0; m < 13; m++) expected *= p[m][outcomes[m]];
        assertEquals(expected, calc.probability(RowValueCalculator.encode(outcomes)), 1e-15);
    }

    @Test
    void payoutFallsAsPublicShareRises() {
        RowValueCalculator calc = calculator();
        assertEquals(POOL13, calc.payoutForPublicShare(0), 1e-6);           // nobody else → whole pool
        assertTrue(calc.payoutForPublicShare(1e-7) > calc.payoutForPublicShare(1e-5));
        // Very popular row: ~ pool / (N q)
        double q = 1e-3;
        assertEquals(POOL13 / (NET_SALE * q), calc.payoutForPublicShare(q), POOL13 / (NET_SALE * q) * 0.01);
    }

    @Test
    void mostLikelyRowIsAllFavourites() {
        RowValueCalculator calc = calculator();
        int[] top = calc.topRows(1, Strategy.MOST_LIKELY, 0);
        int[] favourites = new int[13];
        for (int m = 0; m < 13; m++) {
            double[] o = ODDS[m];
            favourites[m] = o[0] <= o[1] && o[0] <= o[2] ? 0 : (o[1] <= o[2] ? 1 : 2);
        }
        assertEquals(RowValueCalculator.encode(favourites), top[0]);
    }

    @Test
    void topRowsAreSortedAndRespectMinPayout() {
        RowValueCalculator calc = calculator();
        int[] ev = calc.topRows(128, Strategy.EXPECTED_VALUE, 0);
        assertEquals(128, ev.length);
        assertEquals(128, Arrays.stream(ev).distinct().count());
        for (int i = 1; i < ev.length; i++) {
            assertTrue(calc.expectedValue13(ev[i - 1]) >= calc.expectedValue13(ev[i]));
        }

        int[] filtered = calc.topRows(128, Strategy.EXPECTED_VALUE, 200_000);
        for (int row : filtered) {
            assertTrue(calc.expectedPayout13(row) >= 200_000);
        }

        // Most likely rows among those paying at least 400 000 kr, sorted by probability
        int[] likelyMin = calc.topRows(128, Strategy.MOST_LIKELY, 400_000);
        assertEquals(128, likelyMin.length);
        for (int i = 0; i < likelyMin.length; i++) {
            assertTrue(calc.expectedPayout13(likelyMin[i]) >= 400_000);
            if (i > 0) assertTrue(calc.probability(likelyMin[i - 1]) >= calc.probability(likelyMin[i]));
        }
    }

    @Test
    void variedRowsVaryBySeedButStayInPoolAndAboveMinPayout() {
        RowValueCalculator calc = calculator();
        java.util.Set<Integer> pool = Arrays.stream(calc.topRows(750, Strategy.MOST_LIKELY, 400_000)).boxed()
                .collect(java.util.stream.Collectors.toSet());

        int[] a = calc.variedRows(500, 750, 400_000, 1L);
        int[] again = calc.variedRows(500, 750, 400_000, 1L);
        int[] b = calc.variedRows(500, 750, 400_000, 2L);

        assertArrayEquals(a, again);                       // same seed → same rows
        assertFalse(Arrays.equals(a, b));                  // new seed → different rows
        assertEquals(500, a.length);
        assertEquals(500, Arrays.stream(a).distinct().count());
        for (int i = 0; i < a.length; i++) {
            assertTrue(pool.contains(a[i]));
            assertTrue(calc.expectedPayout13(a[i]) >= 400_000);
            if (i > 0) assertTrue(calc.probability(a[i - 1]) >= calc.probability(a[i]));
        }
        // No variation pool → identical to the deterministic selection
        assertArrayEquals(calc.topRows(500, Strategy.MOST_LIKELY, 400_000), calc.variedRows(500, 500, 400_000, 3L));
    }

    @Test
    void hybridRowsComeFromCandidatePoolAndAreSortedByEv() {
        RowValueCalculator calc = calculator();
        int[] pool = calc.topRows(2000, Strategy.MOST_LIKELY, 0);
        java.util.Set<Integer> poolSet = Arrays.stream(pool).boxed().collect(java.util.stream.Collectors.toSet());
        double minPoolProbability = Arrays.stream(pool).mapToDouble(calc::probability).min().orElseThrow();

        int[] hybrid = calc.hybridRows(128, 2000, 0);
        assertEquals(128, hybrid.length);
        for (int i = 0; i < hybrid.length; i++) {
            assertTrue(poolSet.contains(hybrid[i]));
            assertTrue(calc.probability(hybrid[i]) >= minPoolProbability);
            if (i > 0) assertTrue(calc.expectedValue13(hybrid[i - 1]) >= calc.expectedValue13(hybrid[i]));
        }

        // With pool == n the hybrid is just the most likely rows (same set)
        java.util.Set<Integer> likely = Arrays.stream(calc.topRows(128, Strategy.MOST_LIKELY, 0)).boxed()
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<Integer> hybridSame = Arrays.stream(calc.hybridRows(128, 128, 0)).boxed()
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(likely, hybridSame);
    }

    @Test
    void blendWeightsAndClampsAiProbabilities() {
        double[][] odds = new double[13][];
        double[][] ai = new double[13][];
        for (int m = 0; m < 13; m++) {
            odds[m] = new double[]{0.50, 0.30, 0.20};
            ai[m] = new double[]{0.10, 0.30, 0.60}; // AI strongly disagrees
        }

        // weight 0 → odds unchanged, weight 0.25 → 0.40/0.30/0.30 (within ±0.10)
        assertArrayEquals(odds[0], RowValueCalculator.blend(odds, ai, 0, 0.10)[0], 1e-9);
        assertArrayEquals(new double[]{0.40, 0.30, 0.30}, RowValueCalculator.blend(odds, ai, 0.25, 0.10)[0], 1e-9);

        // weight 1 would give 0.10/0.30/0.60 but the clamp limits each move to 0.10, then re-normalises
        double[] clamped = RowValueCalculator.blend(odds, ai, 1.0, 0.10)[0];
        assertArrayEquals(new double[]{0.40, 0.30, 0.30}, clamped, 1e-9);
        assertEquals(1.0, clamped[0] + clamped[1] + clamped[2], 1e-12);

        assertThrows(IllegalArgumentException.class, () -> RowValueCalculator.blend(odds, ai, 1.5, 0.1));
    }

    @Test
    void expectedValueTopRowsBeatMostLikelyOnEv() {
        RowValueCalculator calc = calculator();
        double ev = Arrays.stream(calc.topRows(128, Strategy.EXPECTED_VALUE, 0)).mapToDouble(calc::expectedValue13).sum();
        double fav = Arrays.stream(calc.topRows(128, Strategy.MOST_LIKELY, 0)).mapToDouble(calc::expectedValue13).sum();
        assertTrue(ev > fav, "EV selection should have higher modelled EV than favourites");
    }

    @Test
    void spikesAreInEverySelectedRowAndProbabilitiesStayUnconditional() {
        int[] spikes = RowSelectionService.parseSpikes("X-2----------");
        RowValueCalculator free = calculator();
        RowValueCalculator spiked = new RowValueCalculator(RowValueCalculator.probabilitiesFromOdds(ODDS),
                RowValueCalculator.normalise(SF), NET_SALE, POOL13, spikes);

        int[] rows = spiked.topRows(500, Strategy.MOST_LIKELY, 0);
        assertEquals(500, rows.length);
        for (int row : rows) {
            assertEquals(1, RowValueCalculator.outcome(row, 0), "match 1 spiked on X");
            assertEquals(2, RowValueCalculator.outcome(row, 2), "match 3 spiked on 2");
            assertEquals(free.probability(row), spiked.probability(row), 1e-15);
        }

        // 11 spikes leave 3^2 = 9 possible rows
        int[] eleven = RowSelectionService.parseSpikes("1X211X22X11--");
        RowValueCalculator tight = new RowValueCalculator(RowValueCalculator.probabilitiesFromOdds(ODDS),
                RowValueCalculator.normalise(SF), NET_SALE, POOL13, eleven);
        assertEquals(9, tight.topRows(100, Strategy.MOST_LIKELY, 0).length);

        assertThrows(IllegalArgumentException.class, () -> RowSelectionService.parseSpikes("1X2"));
        assertThrows(IllegalArgumentException.class, () -> RowSelectionService.parseSpikes("A------------"));
    }

    @Test
    void customProbabilitiesParseNormaliseAndFloor() {
        double[][] c = RowSelectionService.parseCustomProbabilities("-;140,40,20;-;-;-;-;-;-;-;-;-;0,0,100;-");
        assertNull(c[0]);
        assertArrayEquals(new double[]{0.7, 0.2, 0.1}, c[1], 1e-9);
        // 0 % is lifted to the floor so no row becomes impossible
        assertTrue(c[11][0] > 0 && c[11][1] > 0);
        assertEquals(1.0, c[11][0] + c[11][1] + c[11][2], 1e-12);

        assertThrows(IllegalArgumentException.class, () -> RowSelectionService.parseCustomProbabilities("-;-"));
        assertThrows(IllegalArgumentException.class,
                () -> RowSelectionService.parseCustomProbabilities("0,0,0;-;-;-;-;-;-;-;-;-;-;-;-"));
        assertThrows(IllegalArgumentException.class,
                () -> RowSelectionService.parseCustomProbabilities("-5,50,50;-;-;-;-;-;-;-;-;-;-;-;-"));
    }

    @Test
    void customProbabilitiesBlankSignsShareTheRestInModelProportions() {
        double[][] model = new double[13][];
        for (int m = 0; m < 13; m++) model[m] = new double[]{0.4, 0.4, 0.2};
        double[][] c = RowSelectionService.parseCustomProbabilities(
                "50,,;-;,-,10;,,;-;-;-;-;-;-;-;-;120,,", model);
        // 1 locked at 50 %, X and 2 split the other 50 % as 40:20
        assertArrayEquals(new double[]{0.5, 1.0 / 3, 1.0 / 6}, c[0], 1e-9);
        // 2 locked at 10 %, 1 and X split 90 % equally (model 40:40)
        assertArrayEquals(new double[]{0.45, 0.45, 0.1}, c[2], 1e-9);
        // all blank → model
        assertNull(c[3]);
        // locked over 100 % is capped so the blanks keep the floor
        assertEquals(1.0, c[12][0] + c[12][1] + c[12][2], 1e-12);
        assertTrue(c[12][1] > 0 && c[12][2] > 0 && c[12][0] > 0.99);
        // without a model the blanks share equally
        double[][] eq = RowSelectionService.parseCustomProbabilities("60,,;-;-;-;-;-;-;-;-;-;-;-;-");
        assertArrayEquals(new double[]{0.6, 0.2, 0.2}, eq[0], 1e-9);
    }

    @Test
    void customProbabilitiesMoveRowsTowardsTheUsersSignAndRaisePayout() {
        // Match 2 is ~84 % "1" for the public and ~80 % by the odds. The user believes more in X.
        double[][] model = RowValueCalculator.probabilitiesFromOdds(ODDS);
        double[][] mine = model.clone();
        mine[1] = new double[]{0.45, 0.40, 0.15};

        RowValueCalculator before = calculator();
        RowValueCalculator after = new RowValueCalculator(mine, RowValueCalculator.normalise(SF), NET_SALE, POOL13);

        int[] rowsBefore = before.topRows(1000, Strategy.MOST_LIKELY, 400_000);
        int[] rowsAfter = after.topRows(1000, Strategy.MOST_LIKELY, 400_000);
        long xBefore = Arrays.stream(rowsBefore).filter(r -> RowValueCalculator.outcome(r, 1) == 1).count();
        long xAfter = Arrays.stream(rowsAfter).filter(r -> RowValueCalculator.outcome(r, 1) == 1).count();
        assertTrue(xAfter > xBefore, "more rows with X in match 2: " + xBefore + " → " + xAfter);

        double avgBefore = Arrays.stream(rowsBefore).mapToDouble(before::expectedPayout13).average().orElse(0);
        double avgAfter = Arrays.stream(rowsAfter).mapToDouble(after::expectedPayout13).average().orElse(0);
        assertTrue(avgAfter > avgBefore, "X is understreckat, so the average payout rises");
    }

    @Test
    void spikeParsingRejectsInvalidSigns() {
        assertThrows(IllegalArgumentException.class, () -> RowSelectionService.parseSpikes("A------------"));
    }

    @Test
    void aloneChanceIsPoissonZeroOtherWinners() {
        RowValueCalculator calc = calculator();
        int row = calc.topRows(1, Strategy.MOST_LIKELY, 0)[0];
        double lambda = NET_SALE * calc.publicShare(row);
        assertEquals(lambda, calc.expectedOtherWinners(row), 1e-9);
        assertEquals(Math.exp(-lambda), calc.aloneChance(row), 1e-12);
        assertEquals(calc.probability(row) * Math.exp(-lambda), calc.soloProbability(row), 1e-15);
        // The favourite row is played by many — we would almost never be alone on it
        assertTrue(calc.aloneChance(row) < 0.01, "alone on the favourite row: " + calc.aloneChance(row));
    }

    @Test
    void soloStrategyMaximisesChanceOfBeingTheOnlyWinner() {
        RowValueCalculator calc = calculator();
        int[] solo = calc.topRows(500, Strategy.SOLO_WIN, 0);
        int[] likely = calc.topRows(500, Strategy.MOST_LIKELY, 0);
        for (int i = 1; i < solo.length; i++) {
            assertTrue(calc.soloProbability(solo[i - 1]) >= calc.soloProbability(solo[i]), "sorted best first");
        }
        double soloSum = Arrays.stream(solo).mapToDouble(calc::soloProbability).sum();
        double likelySum = Arrays.stream(likely).mapToDouble(calc::soloProbability).sum();
        assertTrue(soloSum > likelySum, "solo " + soloSum + " vs likely " + likelySum);
        // ...while the most likely rows still have the higher chance of 13 rätt as such
        double soloP = Arrays.stream(solo).mapToDouble(calc::probability).sum();
        double likelyP = Arrays.stream(likely).mapToDouble(calc::probability).sum();
        assertTrue(likelyP >= soloP);
    }

    @Test
    void minAloneChanceFiltersRows() {
        RowValueCalculator calc = calculator();
        int[] rows = calc.topRows(500, Strategy.MOST_LIKELY, 0, 0.5);
        assertEquals(500, rows.length);
        for (int row : rows) {
            assertTrue(calc.aloneChance(row) >= 0.5 - 1e-12, "alone " + calc.aloneChance(row));
        }
        assertArrayEquals(calc.topRows(200, Strategy.SOLO_WIN, 0), calc.topRows(200, Strategy.SOLO_WIN, 0, 0));
    }

    @Test
    void variedSoloRowsStayInSoloPool() {
        RowValueCalculator calc = calculator();
        java.util.Set<Integer> pool = Arrays.stream(calc.topRows(750, Strategy.SOLO_WIN, 0, 0.3)).boxed()
                .collect(java.util.stream.Collectors.toSet());
        int[] a = calc.variedRows(500, 750, 0, 7L, Strategy.SOLO_WIN, 0.3);
        assertEquals(500, a.length);
        assertEquals(500, Arrays.stream(a).distinct().count());
        assertTrue(Arrays.stream(a).allMatch(pool::contains));
        assertArrayEquals(a, calc.variedRows(500, 750, 0, 7L, Strategy.SOLO_WIN, 0.3));
    }

    @Test
    void modeParsing() {
        assertEquals(RowSelectionService.Mode.LIKELY, RowSelectionService.Mode.parse(null));
        assertEquals(RowSelectionService.Mode.SOLO, RowSelectionService.Mode.parse("solo"));
        assertEquals(RowSelectionService.Mode.SOLO, RowSelectionService.Mode.parse("Ensam"));
        assertThrows(IllegalArgumentException.class, () -> RowSelectionService.Mode.parse("x"));
    }

    @Test
    void excludedSignsNeverAppearInRows() {
        boolean[][] excluded = new boolean[13][3];
        excluded[1][0] = true;                       // match 2: not 1 (the 84 % favourite)
        excluded[2][2] = true;                       // match 3: not 2
        excluded[3][1] = excluded[3][2] = true;      // match 4: only 1 left
        RowValueCalculator calc = new RowValueCalculator(RowValueCalculator.probabilitiesFromOdds(ODDS),
                RowValueCalculator.normalise(SF), NET_SALE, POOL13, null, excluded);
        for (Strategy s : Strategy.values()) {
            int[] rows = calc.topRows(500, s, 0);
            assertEquals(500, rows.length);
            for (int row : rows) {
                assertNotEquals(0, RowValueCalculator.outcome(row, 1));
                assertNotEquals(2, RowValueCalculator.outcome(row, 2));
                assertEquals(0, RowValueCalculator.outcome(row, 3));
            }
        }
        // Probabilities stay unconditional: the same row has the same chance with or without exclusions
        int row = calc.topRows(1, Strategy.MOST_LIKELY, 0)[0];
        assertEquals(calculator().probability(row), calc.probability(row), 1e-15);
    }

    @Test
    void excludedParsing() {
        int[] noSpikes = RowSelectionService.parseSpikes(null);
        boolean[][] ex = RowSelectionService.parseExcluded("-;2;1X;;-;-;-;-;-;-;-;-;x", noSpikes);
        assertTrue(ex[1][2]);
        assertTrue(ex[2][0] && ex[2][1] && !ex[2][2]);
        assertTrue(ex[12][1]);
        assertFalse(ex[0][0] || ex[0][1] || ex[0][2]);
        assertThrows(IllegalArgumentException.class,
                () -> RowSelectionService.parseExcluded("1X2;-;-;-;-;-;-;-;-;-;-;-;-", noSpikes));
        assertThrows(IllegalArgumentException.class, () -> RowSelectionService.parseExcluded("2;-", noSpikes));
        assertThrows(IllegalArgumentException.class,
                () -> RowSelectionService.parseExcluded("A;-;-;-;-;-;-;-;-;-;-;-;-", noSpikes));
        int[] spikes = RowSelectionService.parseSpikes("1------------");
        assertThrows(IllegalArgumentException.class,
                () -> RowSelectionService.parseExcluded("1;-;-;-;-;-;-;-;-;-;-;-;-", spikes));
        // Other exclusions in a spiked match are redundant and dropped
        boolean[][] spiked = RowSelectionService.parseExcluded("2;-;-;-;-;-;-;-;-;-;-;-;-", spikes);
        assertFalse(spiked[0][2]);
    }
}
