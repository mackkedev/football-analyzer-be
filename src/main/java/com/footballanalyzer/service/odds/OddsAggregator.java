package com.footballanalyzer.service.odds;

import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Bookmaker;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Event;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Market;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Outcome;

import java.util.*;
import java.util.function.Predicate;

/** Turns one event's bookmaker prices into one consensus price per outcome (the median). Pure, unit tested. */
public final class OddsAggregator {

    private OddsAggregator() {}

    /** Goal line used for Över/Under. */
    public static final double TOTALS_LINE = 2.5;

    /** Median decimal prices per outcome; null where no bookmaker offers the outcome. */
    public record Prices(Double home, Double draw, Double away, Double over25, Double under25,
                         Double bttsYes, Double bttsNo, int bookmakers) {}

    public static Prices prices(Event event) {
        List<Bookmaker> books = event.getBookmakers() == null ? List.of() : event.getBookmakers();
        int h2hBooks = (int) books.stream().filter(b -> market(b, "h2h") != null).count();
        return new Prices(
                median(books, "h2h", o -> sameName(o.getName(), event.getHomeTeam())),
                median(books, "h2h", o -> "Draw".equalsIgnoreCase(o.getName())),
                median(books, "h2h", o -> sameName(o.getName(), event.getAwayTeam())),
                median(books, "totals", o -> "Over".equalsIgnoreCase(o.getName()) && isLine(o)),
                median(books, "totals", o -> "Under".equalsIgnoreCase(o.getName()) && isLine(o)),
                median(books, "btts", o -> "Yes".equalsIgnoreCase(o.getName())),
                median(books, "btts", o -> "No".equalsIgnoreCase(o.getName())),
                h2hBooks);
    }

    private static boolean isLine(Outcome o) {
        return o.getPoint() != null && Math.abs(o.getPoint() - TOTALS_LINE) < 1e-9;
    }

    private static boolean sameName(String a, String b) {
        return a != null && a.equalsIgnoreCase(b);
    }

    private static Market market(Bookmaker b, String key) {
        if (b.getMarkets() == null) return null;
        return b.getMarkets().stream().filter(m -> key.equals(m.getKey())).findFirst().orElse(null);
    }

    /** Median of the first matching outcome per bookmaker for `marketKey`; prices ≤ 1 are ignored. */
    static Double median(List<Bookmaker> books, String marketKey, Predicate<Outcome> which) {
        List<Double> prices = new ArrayList<>();
        for (Bookmaker b : books) {
            Market m = market(b, marketKey);
            if (m == null || m.getOutcomes() == null) continue;
            m.getOutcomes().stream()
                    .filter(o -> o.getPrice() != null && o.getPrice() > 1.0)
                    .filter(which)
                    .findFirst()
                    .ifPresent(o -> prices.add(o.getPrice()));
        }
        if (prices.isEmpty()) return null;
        Collections.sort(prices);
        int mid = prices.size() / 2;
        return prices.size() % 2 == 1 ? prices.get(mid) : (prices.get(mid - 1) + prices.get(mid)) / 2.0;
    }
}
