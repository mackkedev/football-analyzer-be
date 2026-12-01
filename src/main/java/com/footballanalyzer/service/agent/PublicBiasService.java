package com.footballanalyzer.service.agent;

import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Where Svenska folket is systematically wrong: over all settled matches of a product, how often signs with a
 * given streck actually came in. Computed in code from stryktipset_event (results + Svenska Folket).
 */
@Service
@RequiredArgsConstructor
public class PublicBiasService {

    /** Streck buckets in percent: [from, to). */
    static final double[][] BUCKETS = {{0, 10}, {10, 20}, {20, 30}, {30, 45}, {45, 60}, {60, 75}, {75, 101}};
    private static final String[] SIGNS = {"1", "X", "2"};

    private final StryktipsetEventRepository eventRepository;

    /**
     * streckPct = average streck in the group, actualPct = how often the sign came in. edgePp = actual − streck:
     * positive = the public under-plays these signs (value), negative = over-plays them.
     */
    public record Group(String label, int signs, double streckPct, double actualPct, double edgePp) {}

    public record Bias(String product, int matches, List<Group> byStreck, List<Group> bySign, List<Group> favourites) {}

    public Bias bias(String product) {
        // The example round (mock) uses the real product's history
        String source = TipsProduct.base(product);
        return compute(source, eventRepository.findSettledWithStreck(source));
    }

    static Bias compute(String product, List<StryktipsetEvent> events) {
        double[][] bucketSum = new double[BUCKETS.length][3]; // n, streck sum, hits
        double[][] signSum = new double[3][3];
        double[][] favSum = new double[3][3];                  // favourite with streck ≥45 / ≥60 / ≥75
        int matches = 0;
        for (StryktipsetEvent e : events) {
            int outcome = switch (e.getActualResult().trim().toUpperCase()) {
                case "1" -> 0;
                case "X" -> 1;
                case "2" -> 2;
                default -> -1;
            };
            if (outcome < 0) continue;
            double[] s = {e.getSf1().doubleValue(), e.getSfX().doubleValue(), e.getSf2().doubleValue()};
            double total = s[0] + s[1] + s[2];
            if (total <= 0) continue;
            matches++;
            int fav = 0;
            for (int c = 0; c < 3; c++) {
                double pct = s[c] * 100 / total;
                int hit = c == outcome ? 1 : 0;
                for (int b = 0; b < BUCKETS.length; b++) {
                    if (pct >= BUCKETS[b][0] && pct < BUCKETS[b][1]) add(bucketSum[b], pct, hit);
                }
                add(signSum[c], pct, hit);
                if (s[c] > s[fav]) fav = c;
            }
            double favPct = s[fav] * 100 / total;
            int favHit = fav == outcome ? 1 : 0;
            if (favPct >= 45) add(favSum[0], favPct, favHit);
            if (favPct >= 60) add(favSum[1], favPct, favHit);
            if (favPct >= 75) add(favSum[2], favPct, favHit);
        }
        List<Group> byStreck = new ArrayList<>();
        for (int b = 0; b < BUCKETS.length; b++) {
            byStreck.add(group(String.format("%.0f–%.0f %%", BUCKETS[b][0], Math.min(100, BUCKETS[b][1])), bucketSum[b]));
        }
        List<Group> bySign = new ArrayList<>();
        for (int c = 0; c < 3; c++) bySign.add(group(SIGNS[c], signSum[c]));
        List<Group> favourites = List.of(group("Favorit ≥ 45 %", favSum[0]), group("Favorit ≥ 60 %", favSum[1]),
                group("Favorit ≥ 75 %", favSum[2]));
        return new Bias(product, matches, byStreck, bySign, favourites);
    }

    private static void add(double[] acc, double pct, int hit) {
        acc[0]++;
        acc[1] += pct;
        acc[2] += hit;
    }

    private static Group group(String label, double[] acc) {
        if (acc[0] == 0) return new Group(label, 0, 0, 0, 0);
        double streck = acc[1] / acc[0];
        double actual = acc[2] * 100 / acc[0];
        return new Group(label, (int) acc[0], round1(streck), round1(actual), round1(actual - streck));
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
