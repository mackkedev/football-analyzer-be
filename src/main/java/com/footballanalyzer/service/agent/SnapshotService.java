package com.footballanalyzer.service.agent;

import com.footballanalyzer.integration.agent.AgentProviders.OddsProvider;
import com.footballanalyzer.integration.agent.AgentProviders.OddsValue;
import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.model.entity.OddsSnapshot;
import com.footballanalyzer.model.entity.StreckSnapshot;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import com.footballanalyzer.model.entity.StryktipsetEvent;
import com.footballanalyzer.repository.OddsSnapshotRepository;
import com.footballanalyzer.repository.StreckSnapshotRepository;
import com.footballanalyzer.repository.StryktipsetEventRepository;
import com.footballanalyzer.service.rowvalue.RowValueCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Timestamped streck and odds captures, so Friday and Saturday can be compared. */
@Service
@RequiredArgsConstructor
public class SnapshotService {

    public static final String MANUAL = "MANUAL";
    /** A manual streck import this recent is used as is instead of a new capture from the provider. */
    static final long MANUAL_VALID_HOURS = 24;

    private final AgentProducts products;
    private final OddsProvider oddsProvider;
    private final StreckSnapshotRepository streckRepository;
    private final OddsSnapshotRepository oddsRepository;
    private final StryktipsetEventRepository eventRepository;

    /** Streck for this run: a recent manual import if there is one, otherwise a new capture from the provider. */
    @Transactional
    public List<StreckSnapshot> captureStreck(StryktipsetDraw draw) {
        Optional<StreckSnapshot> manual = streckRepository.findFirstByDrawIdAndSourceOrderByCapturedAtDesc(draw.getId(), MANUAL);
        Optional<StreckSnapshot> latest = streckRepository.findFirstByDrawIdOrderByCapturedAtDesc(draw.getId());
        if (manual.isPresent() && latest.isPresent() && manual.get().getCapturedAt().equals(latest.get().getCapturedAt())
                && manual.get().getCapturedAt().isAfter(LocalDateTime.now().minusHours(MANUAL_VALID_HOURS))) {
            return batch(draw.getId(), manual.get().getCapturedAt());
        }
        StryktipsetProvider provider = products.forDraw(draw);
        return save(draw.getId(), provider.streck(draw), provider.source());
    }

    /** Manual import (CSV "nr;1;X;2" or JSON): 13 matches, each summing to about 100 %. */
    @Transactional
    public List<StreckSnapshot> importManual(StryktipsetDraw draw, List<StreckValue> values) {
        int matches = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId()).size();
        if (values.size() != matches) {
            throw new IllegalArgumentException("Strecken måste ha " + matches + " rader (en per match), fick " + values.size() + ".");
        }
        for (StreckValue v : values) {
            if (v.eventNumber() < 1 || v.eventNumber() > matches) {
                throw new IllegalArgumentException("Ogiltigt matchnummer " + v.eventNumber() + ".");
            }
            double sum = v.s1() + v.sX() + v.s2();
            if (v.s1() < 0 || v.sX() < 0 || v.s2() < 0 || sum < 97 || sum > 103) {
                throw new IllegalArgumentException("Match " + v.eventNumber() + ": strecken summerar till "
                        + Math.round(sum) + " %, ska vara 100 %.");
            }
        }
        if (values.stream().map(StreckValue::eventNumber).distinct().count() != values.size()) {
            throw new IllegalArgumentException("Samma matchnummer förekommer flera gånger.");
        }
        return save(draw.getId(), values, MANUAL);
    }

    private List<StreckSnapshot> save(Long drawId, List<StreckValue> values, String source) {
        LocalDateTime at = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        List<StreckSnapshot> rows = new ArrayList<>();
        for (StreckValue v : values) {
            rows.add(StreckSnapshot.builder().drawId(drawId).eventNumber(v.eventNumber())
                    .s1(pct(v.s1())).sX(pct(v.sX())).s2(pct(v.s2())).source(source).capturedAt(at).build());
        }
        rows.sort((a, b) -> a.getEventNumber() - b.getEventNumber());
        return streckRepository.saveAll(rows);
    }

    @Transactional
    public List<OddsSnapshot> captureOdds(StryktipsetDraw draw) {
        LocalDateTime at = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        List<OddsSnapshot> rows = new ArrayList<>();
        for (StryktipsetEvent e : eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId())) {
            Optional<OddsValue> odds = oddsProvider.odds(draw, e);
            if (odds.isEmpty() || odds.get().odds1() <= 1 || odds.get().oddsX() <= 1 || odds.get().odds2() <= 1) continue;
            OddsValue o = odds.get();
            double[] p = RowValueCalculator.probabilitiesFromOdds(new double[][]{{o.odds1(), o.oddsX(), o.odds2()}})[0];
            rows.add(OddsSnapshot.builder().drawId(draw.getId()).eventNumber(e.getEventNumber())
                    .odds1(odds(o.odds1())).oddsX(odds(o.oddsX())).odds2(odds(o.odds2()))
                    .p1(prob(p[0])).pX(prob(p[1])).p2(prob(p[2])).source(o.source()).capturedAt(at).build());
        }
        return oddsRepository.saveAll(rows);
    }

    public List<StreckSnapshot> batch(Long drawId, LocalDateTime capturedAt) {
        return streckRepository.findByDrawIdAndCapturedAtOrderByEventNumberAsc(drawId, capturedAt);
    }

    public List<StreckSnapshot> latestStreck(Long drawId) {
        return streckRepository.findFirstByDrawIdOrderByCapturedAtDesc(drawId)
                .map(s -> batch(drawId, s.getCapturedAt())).orElse(List.of());
    }

    private static BigDecimal pct(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal odds(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal prob(double v) {
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP);
    }
}
