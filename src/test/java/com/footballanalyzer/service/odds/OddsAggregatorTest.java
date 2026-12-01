package com.footballanalyzer.service.odds;

import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Bookmaker;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Event;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Market;
import com.footballanalyzer.integration.oddsapi.dto.OddsApiDtos.Outcome;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OddsAggregatorTest {

    private static Bookmaker book(String key, double home, double draw, double away, Double over, Double under) {
        Market h2h = new Market("h2h", List.of(
                new Outcome("Arsenal", home, null), new Outcome("Draw", draw, null), new Outcome("Brentford", away, null)));
        Market totals = over == null ? null : new Market("totals", List.of(
                new Outcome("Over", 1.40, 1.5), new Outcome("Under", 2.90, 1.5), // other line, ignored
                new Outcome("Over", over, 2.5), new Outcome("Under", under, 2.5)));
        return new Bookmaker(key, key, totals == null ? List.of(h2h) : List.of(h2h, totals));
    }

    @Test
    void medianPerOutcomeAcrossBookmakers() {
        Event e = new Event("ev1", "soccer_epl", null, "Arsenal", "Brentford", List.of(
                book("a", 1.50, 4.40, 6.00, 1.70, 2.10),
                book("b", 1.55, 4.50, 6.50, 1.75, 2.05),
                book("c", 1.60, 4.20, 5.50, null, null)));
        OddsAggregator.Prices p = OddsAggregator.prices(e);
        assertEquals(1.55, p.home());
        assertEquals(4.40, p.draw());
        assertEquals(6.00, p.away());
        assertEquals(1.725, p.over25(), 1e-9); // two books: mean of the middle two
        assertEquals(2.075, p.under25(), 1e-9);
        assertNull(p.bttsYes());
        assertEquals(3, p.bookmakers());
    }

    @Test
    void bttsAndMissingMarkets() {
        Bookmaker btts = new Bookmaker("x", "x", List.of(new Market("btts", List.of(
                new Outcome("Yes", 1.65, null), new Outcome("No", 2.20, null)))));
        OddsAggregator.Prices p = OddsAggregator.prices(new Event("e", "s", null, "A", "B", List.of(btts)));
        assertEquals(1.65, p.bttsYes());
        assertEquals(2.20, p.bttsNo());
        assertNull(p.home());
        assertEquals(0, p.bookmakers());

        OddsAggregator.Prices none = OddsAggregator.prices(new Event("e", "s", null, "A", "B", null));
        assertNull(none.home());
    }
}
