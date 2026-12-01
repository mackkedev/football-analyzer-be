package com.footballanalyzer.service.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.agent.live.SvenskaSpelProviders;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.dto.AgentDtos.*;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.model.entity.AgentRun.Kind;
import com.footballanalyzer.repository.*;
import com.footballanalyzer.service.agent.llm.ScriptedAgentLlm;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

/** Builds the agent page's responses from runs, snapshots, assessments and systems. Read only. */
@Service
@RequiredArgsConstructor
public class AgentViewService {

    private final StryktipsetAgentService agentService;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;
    private final MatchAssessmentRepository assessmentRepository;
    private final SystemProposalRepository proposalRepository;
    private final SystemPickRepository pickRepository;
    private final RoundResultRepository resultRepository;
    private final SnapshotService snapshotService;
    private final OddsSnapshotRepository oddsRepository;
    private final AgentProperties props;
    private final CouponRowRepository couponRowRepository;
    private final AgentLessonRepository lessonRepository;
    private final PlayedCouponRepository playedRepository;
    private final ObjectMapper objectMapper;

    /** Rows of the coupon shown on the page (the full coupon is downloaded as a file). */
    static final int TOP_ROWS = 15;

    /** The newest round the agent has worked on, or this week's round from the database if it hasn't run yet. */
    public Optional<RoundView> latest(String key) {
        String product = agentService.product(key);
        Optional<StryktipsetDraw> withRun = runRepository.findAll().stream()
                .filter(r -> r.getDrawId() != null)
                .sorted(Comparator.comparing(AgentRun::getStartedAt).reversed())
                .map(r -> drawRepository.findById(r.getDrawId()))
                .flatMap(Optional::stream)
                .filter(d -> product.equals(d.getProduct()))
                .findFirst();
        Optional<StryktipsetDraw> current = currentDraw(product);
        // A newer open round without runs yet wins over last week's round
        Optional<StryktipsetDraw> draw = withRun.isPresent() && current.isPresent()
                && current.get().getDrawNumber() > withRun.get().getDrawNumber() ? current : withRun.or(() -> current);
        return draw.map(this::round);
    }

    public Optional<RoundView> round(Long id) {
        return drawRepository.findById(id).map(this::round);
    }

    /**
     * The round the agent plays, from the database (no sync): Europatipset's next weekend round (midweek rounds and
     * stale "Open" rounds are skipped), otherwise the product's current draw.
     */
    private Optional<StryktipsetDraw> currentDraw(String product) {
        if (TipsProduct.EUROPATIPSET.equals(TipsProduct.base(product))) {
            return SvenskaSpelProviders.pickWeekendDraw(drawRepository.findOpenDraws(product), LocalDateTime.now());
        }
        return drawRepository.findCurrent(product);
    }

    public List<RoundSummary> rounds(String key) {
        String product = agentService.product(key);
        Set<Long> drawIds = new LinkedHashSet<>();
        runRepository.findAll().stream().filter(r -> r.getDrawId() != null)
                .sorted(Comparator.comparing(AgentRun::getStartedAt).reversed())
                .forEach(r -> drawIds.add(r.getDrawId()));
        List<RoundSummary> out = new ArrayList<>();
        for (Long id : drawIds) {
            StryktipsetDraw d = drawRepository.findById(id).orElse(null);
            if (d == null || !product.equals(d.getProduct())) continue;
            Optional<SystemProposal> p = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(id, Kind.FULL.name());
            Optional<RoundResult> r = p.flatMap(x -> resultRepository.findByProposalId(x.getId()));
            String status = runRepository.findFirstByDrawIdOrderByStartedAtDesc(id).map(x -> x.getStatus().name()).orElse(null);
            Optional<PlayedCoupon> played = playedRepository.findByDrawIdOrderByUploadedAtDesc(id).stream().findFirst();
            out.add(new RoundSummary(d.getId(), d.getDrawNumber(), d.getRegCloseTime(), d.getDrawState(), status,
                    p.map(SystemProposal::getRowsCount).orElse(null), p.map(SystemProposal::getCostSek).orElse(null),
                    p.map(x -> x.getP13().doubleValue()).orElse(null), r.map(RoundResult::getCorrect).orElse(null),
                    r.map(x -> x.getWinningsSek().doubleValue()).orElse(null),
                    played.map(PlayedCoupon::getRowsCount).orElse(null), played.map(PlayedCoupon::getCorrect).orElse(null),
                    played.map(x -> x.getWinningsSek() == null ? null : x.getWinningsSek().doubleValue()).orElse(null)));
        }
        out.sort(Comparator.comparing(RoundSummary::drawNumber).reversed());
        return out;
    }

    public Optional<RunView> run(Long runId) {
        return runRepository.findById(runId).map(run -> {
            Integer drawNumber = run.getDrawId() == null ? null
                    : drawRepository.findById(run.getDrawId()).map(StryktipsetDraw::getDrawNumber).orElse(null);
            List<StepView> steps = stepRepository.findByRunIdOrderBySeqAsc(runId).stream()
                    .map(s -> new StepView(s.getSeq(), s.getStepType(), s.getTool(), s.getInputJson(), s.getOutputText(),
                            Boolean.TRUE.equals(s.getIsError()), s.getDurationMs(), s.getInputTokens(), s.getOutputTokens(),
                            s.getCostUsd().doubleValue(), s.getCreatedAt()))
                    .toList();
            return new RunView(summary(run), run.getDrawId(), drawNumber, steps);
        });
    }

    // ==========================================

    private RoundView round(StryktipsetDraw draw) {
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        Optional<AgentRun> latestRun = runRepository.findFirstByDrawIdOrderByStartedAtDesc(draw.getId());
        Optional<SystemProposal> full = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(draw.getId(), Kind.FULL.name());
        Optional<SystemProposal> check = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(draw.getId(), Kind.CHECK.name())
                .filter(c -> full.isEmpty() || c.getCreatedAt().isAfter(full.get().getCreatedAt()));

        List<StreckSnapshot> streck = snapshotService.latestStreck(draw.getId());
        List<StreckSnapshot> fridayStreck = full.map(SystemProposal::getStreckCapturedAt)
                .map(at -> snapshotService.batch(draw.getId(), at)).orElse(List.of());
        List<MatchAssessment> assessments = full.map(p -> assessmentRepository.findByRunIdOrderByEventNumberAsc(p.getRunId()))
                .orElse(List.of());
        List<SystemPick> picks = full.map(p -> pickRepository.findByProposalIdOrderByEventNumberAsc(p.getId())).orElse(List.of());
        List<SystemPick> checkPicks = check.map(p -> pickRepository.findByProposalIdOrderByEventNumberAsc(p.getId())).orElse(List.of());
        List<OddsSnapshot> odds = oddsRepository.findFirstByDrawIdOrderByCapturedAtDesc(draw.getId())
                .map(o -> oddsRepository.findByDrawIdAndCapturedAtOrderByEventNumberAsc(draw.getId(), o.getCapturedAt()))
                .orElse(List.of());

        List<MatchView> matches = new ArrayList<>();
        for (StryktipsetEvent e : events) {
            int no = e.getEventNumber();
            Optional<MatchAssessment> a = assessments.stream().filter(x -> x.getEventNumber() == no).findFirst();
            Optional<SystemPick> pick = picks.stream().filter(x -> x.getEventNumber() == no).findFirst();
            Optional<OddsSnapshot> o = odds.stream().filter(x -> x.getEventNumber() == no).findFirst();
            double[] s = streck.stream().filter(x -> x.getEventNumber() == no).findFirst().map(StreckSnapshot::fractions)
                    .orElseGet(() -> eventStreck(e));
            double[] fs = fridayStreck.stream().filter(x -> x.getEventNumber() == no).findFirst()
                    .map(StreckSnapshot::fractions).orElse(null);
            matches.add(new MatchView(no, e.getHomeTeam(), e.getAwayTeam(), e.getLeagueName(), e.getKickoffTime(),
                    s, fs,
                    a.map(MatchAssessment::marketProbabilities).orElseGet(() -> o.map(OddsSnapshot::probabilities).orElse(null)),
                    o.map(x -> new double[]{x.getOdds1().doubleValue(), x.getOddsX().doubleValue(), x.getOdds2().doubleValue()}).orElse(null),
                    a.map(MatchAssessment::probabilities).orElse(null),
                    pick.map(SystemPick::getSigns).orElse(null), pick.map(SystemPick::getPickType).orElse(null),
                    pick.map(x -> new int[]{x.getRows1(), x.getRowsX(), x.getRows2()}).orElse(null),
                    checkPicks.stream().filter(x -> x.getEventNumber() == no).findFirst().map(SystemPick::getSigns).orElse(null),
                    a.map(MatchAssessment::getAdjustmentReason).orElse(null), a.map(MatchAssessment::getSummary).orElse(null),
                    a.map(MatchAssessment::getUncertain).orElse(false), a.map(x -> json(x.getNewsJson())).orElse(null),
                    e.getActualResult(), e.getHomeGoals(), e.getAwayGoals()));
        }

        // The system shown comes from the Friday run (the latest run may be the settlement, which uses no model)
        boolean simulated = full.flatMap(p -> runRepository.findById(p.getRunId())).or(() -> latestRun)
                .map(r -> ScriptedAgentLlm.MODEL.equals(r.getModel())).orElse(false);
        return new RoundView(draw.getId(), draw.getProduct(), draw.getDrawNumber(), draw.getDrawState(),
                draw.getRegCloseTime(), props.product(draw.getProduct()).getBudgetSek(), simulated, latestRun.map(this::summary).orElse(null),
                full.map(this::proposal).orElse(null), check.map(this::proposal).orElse(null),
                streck.isEmpty() ? null : streck.get(0).getCapturedAt(), streck.isEmpty() ? null : streck.get(0).getSource(),
                matches, lessonRepository.findByDrawId(draw.getId()).map(this::lesson).orElse(null),
                playedRepository.findByDrawIdOrderByUploadedAtDesc(draw.getId()).stream().map(this::played).toList(),
                TipsProduct.base(draw.getProduct()), nextRuns(props.product(draw.getProduct()).getCron(), ZonedDateTime.now(STOCKHOLM)),
                openMidweekSpelstopp(draw));
    }

    /**
     * Europatipset round shown after its spelstopp: the spelstopp of the open midweek round, after which Svenska Spel
     * usually opens the next weekend round. Null otherwise.
     */
    private LocalDateTime openMidweekSpelstopp(StryktipsetDraw draw) {
        LocalDateTime now = LocalDateTime.now();
        if (!TipsProduct.EUROPATIPSET.equals(TipsProduct.base(draw.getProduct())) || draw.getRegCloseTime() == null
                || draw.getRegCloseTime().isAfter(now)) {
            return null;
        }
        return drawRepository.findOpenDraws(draw.getProduct()).stream()
                .map(StryktipsetDraw::getRegCloseTime)
                .filter(t -> t != null && t.isAfter(now))
                .min(Comparator.naturalOrder()).orElse(null);
    }

    static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");

    /** Next firing of each cron after now, in Stockholm local time; null for a cron that can't be parsed. */
    static NextRuns nextRuns(AgentProperties.Cron cron, ZonedDateTime now) {
        return new NextRuns(next(cron.getFull(), now), next(cron.getCheck(), now), next(cron.getSettle(), now));
    }

    private static LocalDateTime next(String expression, ZonedDateTime now) {
        try {
            ZonedDateTime next = CronExpression.parse(expression).next(now);
            return next == null ? null : next.withZoneSameInstant(STOCKHOLM).toLocalDateTime();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private ProposalView proposal(SystemProposal p) {
        List<String> signs = pickRepository.findByProposalIdOrderByEventNumberAsc(p.getId()).stream()
                .map(SystemPick::getSigns).toList();
        ResultView result = resultRepository.findByProposalId(p.getId())
                .map(r -> new ResultView(r.getCorrect(), r.getWinningsSek().doubleValue(), json(r.getRowsByCorrect()),
                        r.getOutcomeRow(), r.getSettledAt()))
                .orElse(null);
        return new ProposalView(p.getId(), p.getRunId(), p.getKind(), p.getRowsCount(), p.getCostSek(), p.getBudgetSek(),
                p.getP13().doubleValue(), p.getValueIndex().doubleValue(), p.getAlpha().doubleValue(),
                p.getStreckCapturedAt(), p.getHeadline(), json(p.getBestValueJson()), json(p.getOverstreckadeJson()),
                json(p.getWatchlistJson()), json(p.getChangesJson()), signs, p.getCreatedAt(), result,
                p.getStrategy(), p.getPayoutFloor(), p.getSpikes(), p.getExcluded(), p.getCouponReason(),
                p.getExpectedReturn() == null ? null : p.getExpectedReturn().doubleValue(),
                p.getSoloP13() == null ? null : p.getSoloP13().doubleValue(), p.getMinPayout(), p.getMaxPayout(),
                p.getNetSaleUsed(),
                couponRowRepository.findByProposalIdOrderBySeqAsc(p.getId()).stream().limit(TOP_ROWS)
                        .map(r -> new RowView(r.getSeq(), r.getSigns(), r.getProbability().doubleValue(), r.getEstPayout(),
                                r.getAloneChance().doubleValue()))
                        .toList());
    }

    public LessonView lesson(AgentLesson l) {
        Integer drawNumber = drawRepository.findById(l.getDrawId()).map(StryktipsetDraw::getDrawNumber).orElse(null);
        return new LessonView(l.getDrawId(), drawNumber, l.getModel(), l.getSummary(), json(l.getPublicMistakes()),
                json(l.getOwnMistakes()), json(l.getLessons()), l.getCreatedAt());
    }

    public PlayedView played(PlayedCoupon p) {
        return new PlayedView(p.getId(), p.getFileName(), p.getRowsCount(), p.getUploadedAt(), p.getCorrect(),
                p.getWinningsSek() == null ? null : p.getWinningsSek().doubleValue(), json(p.getRowsByCorrect()));
    }

    /**
     * The agent's latest coupon for the current draw of {@code product} (Saturday's if it is newer than Friday's),
     * as inputs for "Kupong & rader". Empty when the agent has no reduced coupon for that draw.
     */
    public Optional<AgentFrame> agentFrame(String product) {
        Optional<StryktipsetDraw> draw = drawRepository.findCurrent(product);
        if (draw.isEmpty()) return Optional.empty();
        Long drawId = draw.get().getId();
        Optional<SystemProposal> full = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(drawId, Kind.FULL.name());
        Optional<SystemProposal> check = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(drawId, Kind.CHECK.name())
                .filter(c -> full.isEmpty() || c.getCreatedAt().isAfter(full.get().getCreatedAt()));
        Optional<SystemProposal> proposal = check.or(() -> full).filter(p -> p.getStrategy() != null);
        if (proposal.isEmpty()) return Optional.empty();
        SystemProposal p = proposal.get();

        Map<Integer, double[]> probabilities = new TreeMap<>();
        for (MatchAssessment a : assessmentRepository.findByRunIdOrderByEventNumberAsc(p.getRunId())) {
            double[] f = a.probabilities();
            probabilities.put(a.getEventNumber(), new double[]{pct2(f[0]), pct2(f[1]), pct2(f[2])});
        }
        Map<Integer, String> spikes = new TreeMap<>();
        LessonService.parseSpikes(p.getSpikes()).forEach((no, idx) -> spikes.put(no, new String[]{"1", "X", "2"}[idx]));
        Map<Integer, List<String>> excluded = new TreeMap<>();
        LessonService.parseExcluded(p.getExcluded()).forEach((no, signs) ->
                excluded.put(no, signs.chars().mapToObj(c -> String.valueOf((char) c)).toList()));
        boolean simulated = runRepository.findById(p.getRunId())
                .map(r -> ScriptedAgentLlm.MODEL.equals(r.getModel())).orElse(false);
        return Optional.of(new AgentFrame(drawId, draw.get().getDrawNumber(), p.getKind(), p.getCreatedAt(),
                p.getStreckCapturedAt(), p.getRowsCount(), p.getPayoutFloor(),
                "SOLO".equals(p.getStrategy()) ? "solo" : "value", probabilities, spikes, excluded,
                p.getCouponReason(), simulated));
    }

    private static double pct2(double fraction) {
        return Math.round(fraction * 10000) / 100.0;
    }

    /** Recent post-mortems for the lessons page. */
    public List<LessonView> lessons(String key) {
        String product = agentService.product(key);
        return lessonRepository.findTop10ByOrderByCreatedAtDesc().stream()
                .filter(l -> drawRepository.findById(l.getDrawId()).map(d -> product.equals(d.getProduct())).orElse(false))
                .map(this::lesson).toList();
    }

    private RunSummary summary(AgentRun r) {
        return new RunSummary(r.getId(), r.getKind().name(), r.getTrigger(), r.getStatus().name(), r.getModel(),
                r.getStartedAt(), r.getFinishedAt(), r.getToolCalls(), r.getInputTokens(), r.getOutputTokens(),
                r.getCostUsd().doubleValue(), r.getError(), r.getFinalText());
    }

    private static double[] eventStreck(StryktipsetEvent e) {
        if (e.getSf1() == null || e.getSfX() == null || e.getSf2() == null) return null;
        return new double[]{pct(e.getSf1()), pct(e.getSfX()), pct(e.getSf2())};
    }

    private static double pct(BigDecimal v) {
        return v.doubleValue() / 100;
    }

    private JsonNode json(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return objectMapper.readTree(s);
        } catch (Exception e) {
            return null;
        }
    }
}
