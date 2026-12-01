package com.footballanalyzer.integration.agent.mock;

import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.model.entity.StryktipsetPayout;
import com.footballanalyzer.repository.StreckSnapshotRepository;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.repository.StryktipsetPayoutRepository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Example round stored as product "stryktipset-mock" / "europatipset-mock", so it never mixes with the real pages.
 * Streck: the analysis values for the first capture of a draw, the check values (two big moves) after that.
 * Wired per product by {@link MockProviders}.
 */
public class MockStryktipsetProvider implements StryktipsetProvider {

    private final String product;
    /** Draw number of the round on 2026-11-28's weekend; one more per week. */
    private final int baseDrawNumber;
    /** Spelstopp: days after that week's Saturday, and time of day. */
    private final int closeDaysAfterSaturday;
    private final LocalTime closeTime;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetPayoutRepository payoutRepository;
    private final StreckSnapshotRepository streckSnapshotRepository;

    public MockStryktipsetProvider(String product, int baseDrawNumber, int closeDaysAfterSaturday, LocalTime closeTime,
                                   StryktipsetDrawRepository drawRepository, StryktipsetEventRepository eventRepository,
                                   StryktipsetPayoutRepository payoutRepository,
                                   StreckSnapshotRepository streckSnapshotRepository) {
        this.product = product;
        this.baseDrawNumber = baseDrawNumber;
        this.closeDaysAfterSaturday = closeDaysAfterSaturday;
        this.closeTime = closeTime;
        this.drawRepository = drawRepository;
        this.eventRepository = eventRepository;
        this.payoutRepository = payoutRepository;
        this.streckSnapshotRepository = streckSnapshotRepository;
    }

    @Override
    @Transactional
    public StryktipsetDraw currentRound() {
        LocalDate saturday = MockRoundData.nextSaturday(LocalDateTime.now());
        int number = MockRoundData.drawNumber(saturday) - 4981 + baseDrawNumber;
        LocalDate closeDay = saturday.plusDays(closeDaysAfterSaturday);
        return drawRepository.findByProductAndDrawNumber(product, number)
                .orElseGet(() -> create(number, closeDay));
    }

    private StryktipsetDraw create(int number, LocalDate saturday) {
        StryktipsetDraw draw = new StryktipsetDraw();
        draw.setProduct(product);
        draw.setDrawNumber(number);
        draw.setDrawState("Open");
        draw.setRegCloseTime(saturday.atTime(closeTime));
        draw = drawRepository.save(draw);

        List<StryktipsetEvent> events = new ArrayList<>();
        for (int i = 0; i < MockRoundData.MATCHES.size(); i++) {
            MockRoundData.Match m = MockRoundData.MATCHES.get(i);
            StryktipsetEvent e = new StryktipsetEvent();
            e.setDraw(draw);
            e.setEventNumber(i + 1);
            e.setHomeTeam(m.home());
            e.setAwayTeam(m.away());
            e.setLeagueName(m.league());
            e.setKickoffTime(saturday.atTime(closeTime.plusMinutes(1)));
            e.setOdds1(bd(m.odds()[0]));
            e.setOddsX(bd(m.odds()[1]));
            e.setOdds2(bd(m.odds()[2]));
            e.setSf1(bd(m.streckFriday()[0]));
            e.setSfX(bd(m.streckFriday()[1]));
            e.setSf2(bd(m.streckFriday()[2]));
            events.add(e);
        }
        eventRepository.saveAll(events);
        return draw;
    }

    @Override
    public List<StreckValue> streck(StryktipsetDraw draw) {
        boolean saturday = streckSnapshotRepository.findFirstByDrawIdAndSourceOrderByCapturedAtDesc(draw.getId(), source())
                .isPresent();
        List<StreckValue> values = new ArrayList<>();
        for (int i = 0; i < MockRoundData.MATCHES.size(); i++) {
            MockRoundData.Match m = MockRoundData.MATCHES.get(i);
            double[] s = saturday ? m.streckSaturday() : m.streckFriday();
            values.add(new StreckValue(i + 1, s[0], s[1], s[2]));
        }
        return values;
    }

    @Override
    @Transactional
    public boolean fetchResults(StryktipsetDraw draw) {
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        for (StryktipsetEvent e : events) {
            MockRoundData.Match m = MockRoundData.MATCHES.get(e.getEventNumber() - 1);
            e.setActualResult(m.outcome());
            e.setHomeGoals(m.homeGoals());
            e.setAwayGoals(m.awayGoals());
        }
        eventRepository.saveAll(events);

        List<StryktipsetPayout> existing = payoutRepository.findByDrawIdOrderByWinDivAsc(draw.getId());
        for (int div = 0; div < MockRoundData.PAYOUTS.length; div++) {
            int winDiv = div;
            StryktipsetPayout payout = existing.stream().filter(p -> p.getWinDiv() == winDiv).findFirst()
                    .orElseGet(StryktipsetPayout::new);
            payout.setDraw(draw);
            payout.setWinDiv(winDiv);
            payout.setName((13 - winDiv) + " rätt");
            payout.setWinners(MockRoundData.WINNERS[div]);
            payout.setAmount(bd(MockRoundData.PAYOUTS[div]));
            payoutRepository.save(payout);
        }
        draw.setDrawState("Finalized");
        draw.setNetSale(bd(MockRoundData.NET_SALE));
        drawRepository.save(draw);
        return true;
    }

    @Override
    public String source() {
        return "MOCK";
    }

    @Override
    public String product() {
        return product;
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }
}
