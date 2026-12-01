package com.footballanalyzer.service.agent;

import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.integration.agent.live.SvenskaSpelProviders;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.dto.AgentDtos.NextRuns;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Stryktipset and Europatipset side by side: which round, which settings, when the runs fire. */
class AgentProductsTest {

    private static StryktipsetDraw draw(int number, LocalDateTime close) {
        return StryktipsetDraw.builder().id((long) number).product(TipsProduct.EUROPATIPSET).drawNumber(number)
                .drawState("Open").regCloseTime(close).build();
    }

    @Test
    void europatipsetPlaysTheNextWeekendRoundOnly() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 12, 0); // Thursday
        List<StryktipsetDraw> open = List.of(
                draw(2624, LocalDateTime.of(2026, 11, 12, 20, 44)),  // spelstopp passed, still says Open
                draw(2627, LocalDateTime.of(2026, 11, 22, 14, 59)),  // last weekend, passed
                draw(2628, LocalDateTime.of(2026, 11, 26, 18, 59)),  // Thursday: midweek
                draw(2629, LocalDateTime.of(2026, 11, 29, 14, 59)),  // Sunday
                draw(2631, LocalDateTime.of(2026, 12, 6, 14, 59)));  // next Sunday
        assertEquals(2629, SvenskaSpelProviders.pickWeekendDraw(open, now).orElseThrow().getDrawNumber());

        // Only midweek rounds open: nothing to play
        assertTrue(SvenskaSpelProviders.pickWeekendDraw(List.of(draw(2628, LocalDateTime.of(2026, 11, 26, 18, 59))), now)
                .isEmpty());
    }

    @Test
    void productsAreFoundByKeyAndByDraw() {
        AgentProducts products = new AgentProducts(List.of(provider("stryktipset-mock"), provider("europatipset-mock")));

        assertEquals("stryktipset-mock", products.provider(null).product());
        assertEquals("europatipset-mock", products.provider("europatipset").product());
        assertEquals("europatipset", products.provider("europatipset").key());
        assertThrows(IllegalArgumentException.class, () -> products.provider("lotto"));

        StryktipsetDraw europa = StryktipsetDraw.builder().product("europatipset-mock").drawNumber(2629).build();
        assertEquals("europatipset", products.forDraw(europa).key());
        StryktipsetDraw real = StryktipsetDraw.builder().product("europatipset").drawNumber(2629).build();
        assertThrows(IllegalArgumentException.class, () -> products.forDraw(real));
        assertThrows(IllegalStateException.class,
                () -> new AgentProducts(List.of(provider("stryktipset"), provider("stryktipset-mock"))));
    }

    @Test
    void settingsPerProduct() {
        AgentProperties props = new AgentProperties();
        assertEquals(512, props.product("stryktipset").getBudgetSek());
        assertEquals(512, props.product("stryktipset-mock").getBudgetSek());
        assertEquals(192, props.product("europatipset").getBudgetSek());
        assertEquals(15_000, props.product("europatipset-mock").getMinPayoutFloor());
        assertEquals(7_000_000, props.product("europatipset").getDefaultNetSaleSek());
        assertThrows(IllegalArgumentException.class, () -> props.product("lotto"));

        assertEquals("europatipset", TipsProduct.base("Europatipset-mock"));
        assertEquals("Europatipset", TipsProduct.displayName("europatipset-mock"));
        assertEquals("Stryktipset", TipsProduct.displayName("stryktipset"));
    }

    @Test
    void nextRunsFollowTheCron() {
        AgentProperties props = new AgentProperties();
        // Thursday 26 Nov 2026, 12:00 in Stockholm
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 26, 12, 0, 0, 0, AgentViewService.STOCKHOLM);

        NextRuns europa = AgentViewService.nextRuns(props.product("europatipset").getCron(), now);
        assertEquals(LocalDateTime.of(2026, 11, 28, 18, 0), europa.full());
        assertEquals(LocalDateTime.of(2026, 11, 29, 11, 0), europa.check());
        assertEquals(LocalDateTime.of(2026, 11, 30, 10, 0), europa.settle());

        NextRuns stryk = AgentViewService.nextRuns(props.product("stryktipset").getCron(), now);
        assertEquals(LocalDateTime.of(2026, 11, 27, 21, 0), stryk.full());

        AgentProperties.Cron broken = new AgentProperties.Cron();
        broken.setFull("inte en cron");
        assertNull(AgentViewService.nextRuns(broken, now).full());
    }

    private static StryktipsetProvider provider(String product) {
        return new StryktipsetProvider() {
            public StryktipsetDraw currentRound() {
                throw new UnsupportedOperationException();
            }

            public List<StreckValue> streck(StryktipsetDraw draw) {
                return List.of();
            }

            public boolean fetchResults(StryktipsetDraw draw) {
                return false;
            }

            public String source() {
                return "TEST";
            }

            public String product() {
                return product;
            }
        };
    }
}
