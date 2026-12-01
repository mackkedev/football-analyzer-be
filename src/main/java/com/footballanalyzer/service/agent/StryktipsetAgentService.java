package com.footballanalyzer.service.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.integration.agent.AgentProviders.StryktipsetProvider;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.model.entity.AgentRun.Kind;
import com.footballanalyzer.model.entity.AgentRun.Status;
import com.footballanalyzer.repository.*;
import com.footballanalyzer.service.agent.AgentTools.RunContext;
import com.footballanalyzer.service.agent.llm.AgentLlm;
import com.footballanalyzer.service.agent.llm.AgentLlmFactory;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs the agent for Stryktipset and Europatipset: FULL (the analysis and coupon), CHECK (re-check before spelstopp
 * with fresh streck and news) and SETTLE (results and correct count, code only). Manual runs execute in the background.
 */
@Slf4j
@Service
public class StryktipsetAgentService {

    public static final String SCHEDULED = "SCHEDULED";
    public static final String MANUAL = "MANUAL";

    private final AgentProperties props;
    private final AgentProducts products;
    private final SnapshotService snapshotService;
    private final AgentTools agentTools;
    private final AgentRunner runner;
    private final AgentLlmFactory llmFactory;
    private final SettlementService settlementService;
    private final StryktipsetDrawRepository drawRepository;
    private final StryktipsetEventRepository eventRepository;
    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;
    private final MatchAssessmentRepository assessmentRepository;
    private final SystemProposalRepository proposalRepository;
    private final SystemPickRepository pickRepository;
    private final RoundResultRepository resultRepository;
    private final PlayedCouponRepository playedRepository;
    private final CouponRowRepository couponRowRepository;
    private final LessonService lessonService;
    private final ObjectMapper objectMapper;
    /** One run at a time. */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "stryktipset-agent");
        t.setDaemon(true);
        return t;
    });

    public StryktipsetAgentService(AgentProperties props, AgentProducts products, SnapshotService snapshotService,
                                   AgentTools agentTools, AgentRunner runner, AgentLlmFactory llmFactory,
                                   SettlementService settlementService, StryktipsetDrawRepository drawRepository,
                                   StryktipsetEventRepository eventRepository, AgentRunRepository runRepository,
                                   AgentStepRepository stepRepository, MatchAssessmentRepository assessmentRepository,
                                   SystemProposalRepository proposalRepository, SystemPickRepository pickRepository,
                                   RoundResultRepository resultRepository, PlayedCouponRepository playedRepository,
                                   CouponRowRepository couponRowRepository, LessonService lessonService,
                                   ObjectMapper objectMapper) {
        this.props = props;
        this.products = products;
        this.snapshotService = snapshotService;
        this.agentTools = agentTools;
        this.runner = runner;
        this.llmFactory = llmFactory;
        this.settlementService = settlementService;
        this.drawRepository = drawRepository;
        this.eventRepository = eventRepository;
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
        this.assessmentRepository = assessmentRepository;
        this.proposalRepository = proposalRepository;
        this.pickRepository = pickRepository;
        this.resultRepository = resultRepository;
        this.playedRepository = playedRepository;
        this.couponRowRepository = couponRowRepository;
        this.lessonService = lessonService;
        this.objectMapper = objectMapper;
    }

    /** A run already exists for this round. */
    public static class RunInProgress extends RuntimeException {
        public final Long runId;

        public RunInProgress(Long runId) {
            super("En körning pågår redan för omgången (körning " + runId + ").");
            this.runId = runId;
        }
    }

    /** Runs left RUNNING by a restart can never finish. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedRuns() {
        for (AgentRun run : runRepository.findByStatus(Status.RUNNING)) {
            run.setStatus(Status.FAILED);
            run.setError("Avbröts av en omstart av servern.");
            run.setFinishedAt(LocalDateTime.now());
            runRepository.save(run);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** Stored product name of a product's rounds ("stryktipset-mock" for the example round). */
    public String product(String key) {
        return products.provider(key).product();
    }

    // ==========================================
    // Starting runs
    // ==========================================

    /**
     * Manual run from the page/API. roundId null = the product's round this week. Returns at once; the run continues
     * in the background.
     */
    public AgentRun startManual(String key, Long roundId, Kind kind) {
        StryktipsetDraw draw = roundId == null ? resolveForKind(products.provider(key), kind) : drawRepository.findById(roundId)
                .orElseThrow(() -> new IllegalArgumentException("Omgång " + roundId + " finns inte."));
        AgentRun run = createRun(draw, kind, MANUAL);
        executor.submit(() -> execute(run.getId()));
        return run;
    }

    /** Scheduled run, executed synchronously (ShedLock holds the lock meanwhile). */
    public AgentRun runScheduled(String key, Kind kind) {
        StryktipsetDraw draw = resolveForKind(products.provider(key), kind);
        if (kind == Kind.CHECK && proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(draw.getId(), Kind.FULL.name()).isEmpty()) {
            log.info("No analysis for {} #{} — running the full analysis instead of the check", draw.getProduct(), draw.getDrawNumber());
            kind = Kind.FULL;
        }
        AgentRun run = createRun(draw, kind, SCHEDULED);
        execute(run.getId());
        return runRepository.findById(run.getId()).orElse(run);
    }

    /**
     * Whether a scheduled run that was due at {@code due} (JVM local time, like startedAt) has not happened and is
     * still meaningful: FULL/CHECK only before spelstopp and only for the round the time belonged to (within the
     * week before its spelstopp), SETTLE only after spelstopp. A FULL run also covers a CHECK. Cheap when the run
     * already happened: the round is only looked up (which syncs with Svenska Spel) when no such run exists.
     */
    public boolean isMissed(String key, Kind kind, LocalDateTime due) {
        String product = products.provider(key).product();
        boolean done = runRepository.findByStatus(Status.DONE).stream()
                .anyMatch(r -> !r.getStartedAt().isBefore(due) && covers(r.getKind(), kind)
                        && drawRepository.findById(r.getDrawId()).map(d -> product.equals(d.getProduct())).orElse(false));
        if (done) return false;
        StryktipsetDraw draw;
        try {
            draw = resolveForKind(products.provider(key), kind);
        } catch (Exception e) {
            return false; // no open round / nothing to settle
        }
        LocalDateTime close = draw.getRegCloseTime();
        if (close == null) return false;
        if (kind == Kind.SETTLE) return !due.isBefore(close);
        return LocalDateTime.now().isBefore(close) && !due.isBefore(close.minusDays(7)) && due.isBefore(close);
    }

    private static boolean covers(Kind ran, Kind wanted) {
        return ran == wanted || (wanted == Kind.CHECK && ran == Kind.FULL);
    }

    /** FULL/CHECK: this week's round. SETTLE: the product's latest round with a coupon that isn't settled yet. */
    private StryktipsetDraw resolveForKind(StryktipsetProvider provider, Kind kind) {
        if (kind != Kind.SETTLE) return provider.currentRound();
        for (SystemProposal p : proposalRepository.findByKindOrderByCreatedAtDesc(Kind.FULL.name())) {
            Optional<StryktipsetDraw> draw = drawRepository.findById(p.getDrawId());
            if (draw.isPresent() && provider.product().equals(draw.get().getProduct())
                    && resultRepository.findByProposalId(p.getId()).isEmpty()) {
                return draw.get();
            }
        }
        throw new IllegalArgumentException("Det finns inget orättat system att rätta.");
    }

    private synchronized AgentRun createRun(StryktipsetDraw draw, Kind kind, String trigger) {
        runRepository.findFirstByDrawIdAndStatus(draw.getId(), Status.RUNNING).ifPresent(r -> {
            throw new RunInProgress(r.getId());
        });
        return runRepository.save(AgentRun.builder()
                .drawId(draw.getId()).kind(kind).trigger(trigger).status(Status.RUNNING)
                .startedAt(LocalDateTime.now()).build());
    }

    // ==========================================
    // Executing
    // ==========================================

    void execute(Long runId) {
        AgentRun run = runRepository.findById(runId).orElseThrow();
        try {
            StryktipsetDraw draw = drawRepository.findById(run.getDrawId()).orElseThrow();
            if (run.getKind() == Kind.SETTLE) {
                settle(run, draw);
            } else {
                analyse(run, draw);
            }
            run.setStatus(Status.DONE);
        } catch (AgentRunner.AgentAborted e) {
            log.warn("Agent run {} aborted: {}", runId, e.getMessage());
            run.setStatus(Status.ABORTED);
            run.setError(e.getMessage());
        } catch (Exception e) {
            log.error("Agent run {} failed", runId, e);
            run.setStatus(Status.FAILED);
            run.setError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        } finally {
            run.setFinishedAt(LocalDateTime.now());
            runRepository.save(run);
        }
    }

    private void analyse(AgentRun run, StryktipsetDraw draw) {
        List<StryktipsetEvent> events = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId());
        if (events.size() != 13) {
            throw new IllegalStateException("Omgången har " + events.size() + " matcher, väntade 13.");
        }
        List<StreckSnapshot> streck = snapshotService.captureStreck(draw);
        List<OddsSnapshot> odds = snapshotService.captureOdds(draw);

        List<MatchAssessment> previousAssessments = List.of();
        List<SystemPick> previousPicks = List.of();
        List<StreckSnapshot> previousStreck = List.of();
        Optional<SystemProposal> friday = run.getKind() == Kind.CHECK
                ? proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(draw.getId(), Kind.FULL.name())
                : Optional.empty();
        if (friday.isPresent()) {
            previousAssessments = assessmentRepository.findByRunIdOrderByEventNumberAsc(friday.get().getRunId());
            previousPicks = pickRepository.findByProposalIdOrderByEventNumberAsc(friday.get().getId());
            previousStreck = friday.get().getStreckCapturedAt() == null ? List.of()
                    : snapshotService.batch(draw.getId(), friday.get().getStreckCapturedAt());
        }

        AgentLlm llm = llmFactory.create();
        run.setModel(llm.model());
        runRepository.save(run);

        RunContext ctx = new RunContext(run, draw, events, streck, odds, previousAssessments, previousPicks, previousStreck);
        AgentProperties.Product settings = props.product(draw.getProduct());
        String product = TipsProduct.displayName(draw.getProduct());
        String system = AgentPrompts.system(product, settings.getBudgetSek(), props.getMaxAdjustmentPp(),
                props.getMaxToolCalls(), settings.getMinPayoutFloor(), settings.getMaxPayoutFloor(), llm.webSearch(),
                props.getWebSearch().getMaxPerRun());
        String instruction = run.getKind() == Kind.CHECK
                ? AgentPrompts.checkInstruction(product, settings.getBudgetSek())
                : AgentPrompts.fullInstruction(product, settings.getBudgetSek());
        String text = runner.run(run, llm, system, instruction, agentTools.forRun(ctx));
        run.setFinalText(text);

        SystemProposal proposal = proposalRepository.findByRunId(run.getId())
                .orElseThrow(() -> new IllegalStateException("Agenten avslutade utan att bygga något system."));
        if (friday.isPresent()) {
            List<ChangeDetector.Change> changes = ChangeDetector.detect(previousStreck, streck, previousAssessments,
                    assessmentRepository.findByRunIdOrderByEventNumberAsc(run.getId()), previousPicks,
                    pickRepository.findByProposalIdOrderByEventNumberAsc(proposal.getId()), props.getStreckMoveThresholdPp());
            try {
                proposal.setChangesJson(objectMapper.writeValueAsString(changes));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            proposalRepository.save(proposal);
        }
    }

    private void settle(AgentRun run, StryktipsetDraw draw) {
        run.setModel("kod (ingen AI)");
        long t0 = System.currentTimeMillis();
        boolean complete = products.forDraw(draw).fetchResults(draw);
        logStep(run, 1, "fetch_results", complete ? "Alla resultat klara." : "Resultatet är inte klart än.", !complete,
                System.currentTimeMillis() - t0);
        if (!complete) throw new IllegalStateException("Resultatet för omgång " + draw.getDrawNumber() + " är inte klart än.");

        StringBuilder summary = new StringBuilder();
        int seq = 1;
        Optional<SystemProposal> friday = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(draw.getId(), Kind.FULL.name());
        for (Kind kind : new Kind[]{Kind.FULL, Kind.CHECK}) {
            Optional<SystemProposal> p = proposalRepository.findFirstByDrawIdAndKindOrderByCreatedAtDesc(draw.getId(), kind.name())
                    // A Saturday coupon older than the Friday one belongs to an earlier analysis
                    .filter(x -> kind == Kind.FULL || friday.isEmpty() || x.getCreatedAt().isAfter(friday.get().getCreatedAt()));
            if (p.isEmpty()) continue;
            if (couponRowRepository.findByProposalIdOrderBySeqAsc(p.get().getId()).isEmpty()) {
                logStep(run, ++seq, "settle_" + kind.name().toLowerCase(), "Kupongen saknar rader (äldre format) – hoppas över.",
                        false, 0);
                continue;
            }
            long t1 = System.currentTimeMillis();
            RoundResult result = settlementService.settle(p.get());
            String line = (kind == Kind.FULL ? "Agentens kupong" : "Kontrollens kupong") + ": " + result.getCorrect()
                    + " rätt, vinst " + kr(result.getWinningsSek()) + " på " + p.get().getCostSek() + " kr ("
                    + result.getOutcomeRow() + ")";
            logStep(run, ++seq, "settle_" + kind.name().toLowerCase(), line, false, System.currentTimeMillis() - t1);
            summary.append(line).append(". ");
        }
        // The rows the user actually played
        for (PlayedCoupon played : playedRepository.findByDrawIdOrderByUploadedAtDesc(draw.getId())) {
            long t1 = System.currentTimeMillis();
            settlementService.settle(played);
            String line = "Er inlämnade kupong (" + played.getRowsCount() + " rader): " + played.getCorrect()
                    + " rätt, vinst " + kr(played.getWinningsSek());
            logStep(run, ++seq, "settle_played", line, false, System.currentTimeMillis() - t1);
            summary.append(line).append(". ");
        }
        if (summary.isEmpty()) throw new IllegalStateException("Ingen kupong att rätta för omgången.");

        // The agent's own post-mortem of its Friday coupon, read before the next analysis
        Optional<SystemProposal> full = friday.filter(p -> !couponRowRepository.findByProposalIdOrderBySeqAsc(p.getId()).isEmpty());
        if (full.isPresent()) {
            long t1 = System.currentTimeMillis();
            try {
                AgentLlm llm = llmFactory.create();
                LessonService.Written written = lessonService.write(run, draw, full.get(), llm);
                long ms = System.currentTimeMillis() - t1;
                AgentStep.AgentStepBuilder step = AgentStep.builder().runId(run.getId()).seq(++seq).stepType("LLM")
                        .tool("efteranalys").outputText(AgentRunner.truncate(written.lesson().getSummary() + "\n"
                                + written.lesson().getLessons())).durationMs(ms).createdAt(LocalDateTime.now());
                if (written.turn() != null) {
                    double cost = runner.cost(written.turn().inputTokens(), written.turn().outputTokens());
                    step.inputTokens(written.turn().inputTokens()).outputTokens(written.turn().outputTokens())
                            .costUsd(java.math.BigDecimal.valueOf(cost).setScale(4, java.math.RoundingMode.HALF_UP));
                    run.setInputTokens(run.getInputTokens() + written.turn().inputTokens());
                    run.setOutputTokens(run.getOutputTokens() + written.turn().outputTokens());
                    run.setCostUsd(run.getCostUsd().add(java.math.BigDecimal.valueOf(cost).setScale(4, java.math.RoundingMode.HALF_UP)));
                    run.setModel(llm.model());
                }
                stepRepository.save(step.build());
                summary.append("Efteranalys sparad.");
            } catch (Exception e) {
                // The settlement stands even if the post-mortem fails; it can be rerun
                log.warn("Post-mortem for draw #{} failed: {}", draw.getDrawNumber(), e.getMessage());
                logStep(run, ++seq, "efteranalys", "Efteranalysen misslyckades: " + e.getMessage(), true,
                        System.currentTimeMillis() - t1);
                summary.append("Efteranalysen misslyckades.");
            }
        }
        run.setFinalText(summary.toString().trim());
    }

    private static String kr(java.math.BigDecimal v) {
        return v == null ? "0 kr" : String.format(java.util.Locale.forLanguageTag("sv-SE"), "%,.0f kr", v.doubleValue());
    }

    // ==========================================
    // Rows the user actually played
    // ==========================================

    /**
     * The file sent to Svenska Spel ("Stryktipset"/"Europatipset" then "E,1,X,2,…" per row) or plain rows ("1X21…" per line).
     * Replaces earlier uploads for the round. Settled at once if the result is known.
     */
    public PlayedCoupon uploadPlayed(Long roundId, String fileName, String content) {
        StryktipsetDraw draw = drawRepository.findById(roundId)
                .orElseThrow(() -> new IllegalArgumentException("Omgång " + roundId + " finns inte."));
        int matches = eventRepository.findByDrawIdOrderByEventNumberAsc(draw.getId()).size();
        List<String> rows = parsePlayedRows(content, matches);
        playedRepository.deleteAll(playedRepository.findByDrawIdOrderByUploadedAtDesc(draw.getId()));
        PlayedCoupon played = playedRepository.save(PlayedCoupon.builder().drawId(draw.getId()).fileName(fileName)
                .rowsText(String.join("\n", rows)).rowsCount(rows.size()).uploadedAt(LocalDateTime.now()).build());
        try {
            settlementService.outcomeRow(draw.getId());
            return settlementService.settle(played);
        } catch (IllegalStateException notYet) {
            return played;
        }
    }

    static List<String> parsePlayedRows(String content, int matches) {
        if (content == null || content.isBlank()) throw new IllegalArgumentException("Filen är tom.");
        List<String> rows = new java.util.ArrayList<>();
        int lineNo = 0;
        for (String raw : content.split("\\R")) {
            lineNo++;
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String signs;
            if (line.toUpperCase().startsWith("E,")) {
                signs = line.substring(2).replace(",", "").replace(" ", "");
            } else if (line.matches("(?i)[1X2 ]+")) {
                signs = line.replace(" ", "");
            } else {
                if (rows.isEmpty()) continue; // header, e.g. "Stryktipset"
                throw new IllegalArgumentException("Rad " + lineNo + " går inte att läsa: '" + line + "'.");
            }
            signs = signs.toUpperCase();
            if (signs.length() != matches || !signs.matches("[1X2]+")) {
                throw new IllegalArgumentException("Rad " + lineNo + ": väntade " + matches + " tecken (1, X, 2), fick '" + signs + "'.");
            }
            rows.add(signs);
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("Inga rader hittades i filen.");
        return rows;
    }

    /** The agent's coupon as the file Svenska Spel accepts ("Stryktipset" or "Europatipset" on the first line). */
    public String couponFile(Long proposalId) {
        String product = proposalRepository.findById(proposalId).flatMap(p -> drawRepository.findById(p.getDrawId()))
                .map(StryktipsetDraw::getProduct).orElse(null);
        StringBuilder sb = new StringBuilder(TipsProduct.displayName(product)).append("\r\n");
        for (CouponRow row : couponRowRepository.findByProposalIdOrderBySeqAsc(proposalId)) {
            sb.append('E');
            for (char c : row.getSigns().toCharArray()) sb.append(',').append(c);
            sb.append("\r\n");
        }
        return sb.toString();
    }

    private void logStep(AgentRun run, int seq, String tool, String output, boolean error, long ms) {
        stepRepository.save(AgentStep.builder().runId(run.getId()).seq(seq).stepType("TOOL").tool(tool)
                .inputJson("{}").outputText(output).isError(error).durationMs(ms).createdAt(LocalDateTime.now()).build());
    }

    // ==========================================
    // Manual streck import
    // ==========================================

    public List<StreckSnapshot> importStreck(Long roundId, List<StreckValue> values) {
        StryktipsetDraw draw = drawRepository.findById(roundId)
                .orElseThrow(() -> new IllegalArgumentException("Omgång " + roundId + " finns inte."));
        return snapshotService.importManual(draw, values);
    }

    /** "nr;1;X;2" per line. Header, blank lines, % signs and decimal commas are accepted. */
    public static List<StreckValue> parseCsv(String csv) {
        if (csv == null || csv.isBlank()) throw new IllegalArgumentException("Inga streck i importen.");
        List<StreckValue> values = new java.util.ArrayList<>();
        int lineNo = 0;
        for (String raw : csv.split("\\R")) {
            lineNo++;
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split(";");
            if (parts.length != 4) throw new IllegalArgumentException("Rad " + lineNo + ": väntade 'nr;1;X;2', fick '" + line + "'.");
            if (!parts[0].trim().matches("\\d+")) {
                if (lineNo == 1) continue; // header
                throw new IllegalArgumentException("Rad " + lineNo + ": matchnumret måste vara ett heltal.");
            }
            try {
                values.add(new StreckValue(Integer.parseInt(parts[0].trim()), num(parts[1]), num(parts[2]), num(parts[3])));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Rad " + lineNo + ": strecken måste vara tal ('" + line + "').");
            }
        }
        return values;
    }

    private static double num(String s) {
        return Double.parseDouble(s.trim().replace("%", "").replace(',', '.').trim());
    }
}
