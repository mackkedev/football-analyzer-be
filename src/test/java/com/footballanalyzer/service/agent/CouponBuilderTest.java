package com.footballanalyzer.service.agent;

import com.footballanalyzer.service.agent.CouponBuilder.Coupon;
import com.footballanalyzer.service.agent.CouponBuilder.CouponStrategy;
import com.footballanalyzer.service.agent.CouponBuilder.Frame;
import com.footballanalyzer.service.agent.CouponBuilder.Row;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class CouponBuilderTest {

    private static final long NET_SALE = 30_000_000;
    private static final double POOL = 0.39;

    /** 13 matches: a clear favourite the public over-plays, and an under-played draw. */
    private static double[][] probs() {
        double[][] p = new double[13][];
        for (int m = 0; m < 13; m++) p[m] = new double[]{0.50, 0.28, 0.22};
        return p;
    }

    private static double[][] streck() {
        double[][] s = new double[13][];
        for (int m = 0; m < 13; m++) s[m] = new double[]{0.62, 0.20, 0.18};
        return s;
    }

    private static int[] noSpikes() {
        int[] s = new int[13];
        Arrays.fill(s, -1);
        return s;
    }

    @Test
    void rowsAreUniqueWithinBudgetAndAboveTheFloor() {
        Coupon c = CouponBuilder.compute(probs(), streck(), NET_SALE, POOL,
                new Frame(noSpikes(), new boolean[13][3], 100_000, CouponStrategy.VALUE), 512);
        assertEquals(512, c.rows().size());
        assertEquals(512, new HashSet<>(c.rows().stream().map(Row::signs).toList()).size());
        assertTrue(c.rows().stream().allMatch(r -> r.estPayout() >= 100_000));
        assertTrue(c.minPayout() >= 100_000);
        assertEquals(c.rows().stream().mapToDouble(Row::probability).sum(), c.probabilityOf13(), 1e-12);
        // Every row has one sign per match: the counts add up to the rows in each match
        for (int[] counts : c.signCounts()) assertEquals(512, counts[0] + counts[1] + counts[2]);
    }

    @Test
    void higherFloorNeverLowersPayoutsOrRaisesTheChance() {
        // SOLO ranks by chance of being alone, so a low floor lets in likely, low-paying rows
        Coupon low = CouponBuilder.compute(probs(), streck(), NET_SALE, POOL,
                new Frame(noSpikes(), new boolean[13][3], 50_000, CouponStrategy.SOLO), 256);
        Coupon high = CouponBuilder.compute(probs(), streck(), NET_SALE, POOL,
                new Frame(noSpikes(), new boolean[13][3], 1_000_000, CouponStrategy.SOLO), 256);
        assertFalse(high.rows().isEmpty());
        assertTrue(high.minPayout() >= 1_000_000);
        assertTrue(high.minPayout() >= low.minPayout());
        assertTrue(high.probabilityOf13() <= low.probabilityOf13());
    }

    @Test
    void spikesAndExcludedSignsAreRespected() {
        int[] spikes = noSpikes();
        spikes[0] = 1; // X in match 1
        boolean[][] excluded = new boolean[13][3];
        excluded[1][0] = true; // no "1" in match 2
        Coupon c = CouponBuilder.compute(probs(), streck(), NET_SALE, POOL,
                new Frame(spikes, excluded, 50_000, CouponStrategy.SOLO), 300);
        assertFalse(c.rows().isEmpty());
        for (Row r : c.rows()) {
            assertEquals('X', r.signs().charAt(0));
            assertNotEquals('1', r.signs().charAt(1));
        }
        assertEquals(c.rows().size(), c.signCounts()[0][1]);
        assertEquals(0, c.signCounts()[1][0]);
    }

    @Test
    void tooHighFloorGivesFewerRowsWithANote() {
        // Everyone streckar the favourites heavily: only a few rows pay over 1 MSEK... with a tiny turnover none do
        Coupon c = CouponBuilder.compute(probs(), streck(), 100_000, POOL,
                new Frame(noSpikes(), new boolean[13][3], 1_000_000, CouponStrategy.VALUE), 512);
        assertTrue(c.rows().size() < 512);
        assertFalse(c.notes().isEmpty());
    }

    @Test
    void spikeRule() {
        assertFalse(CouponBuilder.spikeAllowed(0.55, 0.75)); // value .73, under 60 %
        assertTrue(CouponBuilder.spikeAllowed(0.65, 0.85));  // value .76 but 65 %
        assertTrue(CouponBuilder.spikeAllowed(0.40, 0.30));  // understreckad
    }
}
