package com.footballanalyzer.integration.agent.live;

import com.footballanalyzer.integration.agent.AgentProviders.OddsProvider;
import com.footballanalyzer.integration.agent.AgentProviders.OddsValue;
import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.service.StryktipsetService;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Real data ('live' profile), reusing the existing Svenska Spel sync: the coupon, Svenska Folket, odds, results and
 * payouts that StryktipsetService already stores in stryktipset_draw / _event / _payout. Stryktipset plays the
 * Saturday round; Europatipset only its weekend round (midweek rounds are skipped).
 */
@Configuration
@Profile("live")
public class SvenskaSpelProviders {

    @Bean
    public StryktipsetProvider svenskaSpelStryktipsetProvider(StryktipsetService stryktipsetService,
                                                               StryktipsetDrawRepository drawRepository,
                                                               StryktipsetEventRepository eventRepository) {
        return provider(TipsProduct.STRYKTIPSET, stryktipsetService, drawRepository, eventRepository, () -> {
            stryktipsetService.syncCoupon(TipsProduct.STRYKTIPSET);
            return drawRepository.findLatestOpen(TipsProduct.STRYKTIPSET).orElseThrow(() ->
                    new IllegalStateException("Ingen öppen Stryktipset-omgång hos Svenska Spel just nu."));
        });
    }

    @Bean
    public StryktipsetProvider svenskaSpelEuropatipsetProvider(StryktipsetService stryktipsetService,
                                                                StryktipsetDrawRepository drawRepository,
                                                                StryktipsetEventRepository eventRepository) {
        return provider(TipsProduct.EUROPATIPSET, stryktipsetService, drawRepository, eventRepository, () -> {
            stryktipsetService.syncCoupon(TipsProduct.EUROPATIPSET);
            return pickWeekendDraw(drawRepository.findOpenDraws(TipsProduct.EUROPATIPSET), LocalDateTime.now())
                    .orElseThrow(() -> new IllegalStateException("Ingen öppen helgomgång av Europatipset just nu."));
        });
    }

    /**
     * Europatipset's next weekend round: open, spelstopp still ahead and on a Saturday or Sunday, nearest first.
     * Several rounds can be open at once (midweek and weekend), and rounds whose spelstopp passed may still say Open.
     */
    public static Optional<StryktipsetDraw> pickWeekendDraw(List<StryktipsetDraw> open, LocalDateTime now) {
        return open.stream()
                .filter(d -> d.getRegCloseTime() != null && d.getRegCloseTime().isAfter(now))
                .filter(d -> d.getRegCloseTime().getDayOfWeek() == DayOfWeek.SATURDAY
                        || d.getRegCloseTime().getDayOfWeek() == DayOfWeek.SUNDAY)
                .min(Comparator.comparing(StryktipsetDraw::getRegCloseTime));
    }

    private static StryktipsetProvider provider(String product, StryktipsetService stryktipsetService,
                                                StryktipsetDrawRepository drawRepository,
                                                StryktipsetEventRepository eventRepository,
                                                Supplier<StryktipsetDraw> current) {
        return new StryktipsetProvider() {
            @Override
            public StryktipsetDraw currentRound() {
                return current.get();
            }

            @Override
            public List<StreckValue> streck(StryktipsetDraw draw) {
                List<StreckValue> values = new ArrayList<>();
                for (StryktipsetEvent e : eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId())) {
                    if (e.getSf1() == null || e.getSfX() == null || e.getSf2() == null) {
                        throw new IllegalStateException("Svenska Folket saknas för match " + e.getEventNumber()
                                + ". Importera strecken manuellt (CSV nr;1;X;2).");
                    }
                    values.add(new StreckValue(e.getEventNumber(), e.getSf1().doubleValue(),
                            e.getSfX().doubleValue(), e.getSf2().doubleValue()));
                }
                return values;
            }

            @Override
            public boolean fetchResults(StryktipsetDraw draw) {
                return stryktipsetService.syncHistoricalDraw(draw.getProduct(), draw.getDrawNumber());
            }

            @Override
            public String source() {
                return "SVS";
            }

            @Override
            public String product() {
                return product;
            }
        };
    }

    /** Odds Svenska Spel publishes per coupon match (current, else opening odds). */
    @Bean
    public OddsProvider svenskaSpelOddsProvider() {
        return (StryktipsetDraw draw, StryktipsetEvent e) -> {
            if (e.getOdds1() != null && e.getOddsX() != null && e.getOdds2() != null) {
                return Optional.of(new OddsValue(d(e.getOdds1()), d(e.getOddsX()), d(e.getOdds2()), "Svenska Spel"));
            }
            if (e.getStartOdds1() != null && e.getStartOddsX() != null && e.getStartOdds2() != null) {
                return Optional.of(new OddsValue(d(e.getStartOdds1()), d(e.getStartOddsX()), d(e.getStartOdds2()),
                        "Svenska Spel (startodds)"));
            }
            return Optional.empty();
        };
    }

    private static double d(BigDecimal v) {
        return v.doubleValue();
    }
}
