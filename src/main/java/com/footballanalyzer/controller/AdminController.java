package com.footballanalyzer.controller;

import com.footballanalyzer.config.FootballDataConfig;
import com.footballanalyzer.integration.footballdata.FootballDataClient;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.service.AccuracyService;
import com.footballanalyzer.service.AnalysisService;
import com.footballanalyzer.service.FixtureService;
import com.footballanalyzer.service.ResultService;
import com.footballanalyzer.service.StryktipsetHistoryService;
import com.footballanalyzer.service.StryktipsetService;
import com.footballanalyzer.service.rowvalue.AiProbabilityService;
import com.footballanalyzer.service.rowvalue.StryktipsetBacktestService;
import com.footballanalyzer.service.TeamFormService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final FixtureService fixtureService;
    private final ResultService resultService;
    private final AnalysisService analysisService;
    private final AccuracyService accuracyService;
    private final StryktipsetService stryktipsetService;
    private final TeamFormService teamFormService;
    private final FootballDataClient footballDataClient;
    private final FootballDataConfig footballDataConfig;
    private final StryktipsetHistoryService historyService;
    private final StryktipsetBacktestService backtestService;
    private final AiProbabilityService aiProbabilityService;
    private final com.footballanalyzer.service.pool.PoolLearningService poolLearningService;
    private final com.footballanalyzer.service.odds.OddsService oddsService;

    /**
     * Import the played matches of earlier seasons (default 2, max 3) for all leagues — the history behind
     * head-to-head stats. One football-data call per league and season (~1 min with the rate limit). A season the
     * API tier doesn't cover is reported per league with its error (e.g. 403).
     */
    @PostMapping("/sync/history-seasons")
    public ResponseEntity<Map<String, Object>> importHistorySeasons(@RequestParam(defaultValue = "2") int seasons) {
        var imports = fixtureService.importPreviousSeasons(seasons);
        int saved = imports.stream().mapToInt(FixtureService.SeasonImport::saved).sum();
        long failed = imports.stream().filter(i -> i.error() != null).count();
        return ResponseEntity.ok(Map.of(
                "message", failed == imports.size() && !imports.isEmpty()
                        ? "Inga tidigare säsonger gick att hämta — API-nivån täcker dem troligen inte"
                        : "History import completed",
                "matchesSaved", saved,
                "seasons", imports));
    }

    /**
     * Fetch bookmaker odds (1X2, Över/Under 2,5, BTTS if enabled) for upcoming league matches from The Odds API.
     * 400 when ODDS_API_KEY is not set.
     */
    @PostMapping("/sync/odds")
    public ResponseEntity<?> syncOdds() {
        try {
            return ResponseEntity.ok(oddsService.syncOdds());
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    /**
     * Manually trigger fixture sync from API-Football.
     */
    @PostMapping("/sync/fixtures")
    public ResponseEntity<Map<String, Object>> syncFixtures() {
        int synced = fixtureService.syncUpcomingFixtures();
        return ResponseEntity.ok(Map.of(
                "message", "Fixture sync completed",
                "fixturesSynced", synced
        ));
    }

    /**
     * Manually trigger result sync for finished matches.
     */
    @PostMapping("/sync/results")
    public ResponseEntity<Map<String, Object>> syncResults() {
        int synced = resultService.syncResults();
        return ResponseEntity.ok(Map.of(
                "message", "Result sync completed",
                "resultsSynced", synced
        ));
    }

    /**
     * Manually trigger league standings sync → populates team_form table.
     */
    @PostMapping("/sync/form")
    public ResponseEntity<Map<String, Object>> syncForm() {
        int synced = teamFormService.syncStandings();
        return ResponseEntity.ok(Map.of(
                "message", "Team form sync completed",
                "teamFormsSynced", synced
        ));
    }

    /**
     * Manually trigger AI analysis for all weekend matches.
     */
    @PostMapping("/sync/analysis")
    public ResponseEntity<Map<String, Object>> syncAnalysis() {
        int analyzed = analysisService.generateWeekendAnalyses();
        return ResponseEntity.ok(Map.of(
                "message", "Analysis generation completed",
                "matchesAnalyzed", analyzed
        ));
    }

    /**
     * Manually trigger accuracy evaluation.
     */
    @PostMapping("/sync/accuracy")
    public ResponseEntity<Map<String, Object>> syncAccuracy() {
        int evaluated = accuracyService.evaluateAll();
        return ResponseEntity.ok(Map.of(
                "message", "Accuracy evaluation completed",
                "matchesEvaluated", evaluated
        ));
    }

    /**
     * Manually trigger Stryktipset coupon sync from Svenska Spel.
     */
    @PostMapping("/sync/stryktipset")
    public ResponseEntity<Map<String, Object>> syncStryktipset(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        int synced = stryktipsetService.syncCoupon(TipsProduct.validate(product));
        return ResponseEntity.ok(Map.of(
                "message", TipsProduct.displayName(product) + " sync completed",
                "eventsSynced", synced
        ));
    }

    /**
     * Manually trigger AI predictions for Stryktipset.
     */
    @PostMapping("/sync/stryktipset/predictions")
    public ResponseEntity<Map<String, Object>> syncStryktipsetPredictions(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        int predicted = stryktipsetService.generatePredictions(TipsProduct.validate(product));
        return ResponseEntity.ok(Map.of(
                "message", TipsProduct.displayName(product) + " prediction generation completed",
                "eventsPredicted", predicted
        ));
    }

    /**
     * Manually trigger 128kr coupon generation (7 halvgarderingar) for Stryktipset.
     */
    @PostMapping("/sync/stryktipset/coupon")
    public ResponseEntity<Map<String, Object>> syncStryktipsetCoupon(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(required = false) String spikes) {
        int saved = stryktipsetService.generateCoupon(TipsProduct.validate(product), spikes);
        return ResponseEntity.ok(Map.of(
                "message", TipsProduct.displayName(product) + " coupon generation completed",
                "eventsSaved", saved
        ));
    }

    /**
     * AI (Gemini + Google Search) estimates 1/X/2 probabilities for the current draw's 13 matches.
     * Used by /api/stryktipset/rows when aiWeight > 0.
     */
    @PostMapping("/sync/stryktipset/ai-probabilities")
    public ResponseEntity<AiProbabilityService.AiProbabilityResult> syncAiProbabilities(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return ResponseEntity.ok(aiProbabilityService.estimate(TipsProduct.validate(product)));
    }

    /**
     * Score saved AI runs of played draws against the result and let the AI write its post-mortem.
     * Also runs hourly from the scheduler.
     */
    @PostMapping("/sync/stryktipset/learn")
    public ResponseEntity<com.footballanalyzer.service.pool.PoolLearningService.LearnResult> learnFromResults(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return ResponseEntity.ok(poolLearningService.learn(TipsProduct.validate(product)));
    }

    /**
     * Backfill the latest {@code count} finalized draws (closing Svenska Folket, opening odds,
     * net sale, outcomes and payouts per prize tier). Already complete draws are skipped unless force=true.
     * Example: POST /api/admin/sync/stryktipset/history?product=stryktipset&count=100
     */
    @PostMapping("/sync/stryktipset/history")
    public ResponseEntity<StryktipsetHistoryService.BackfillReport> syncStryktipsetHistory(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(defaultValue = "50") int count,
            @RequestParam(defaultValue = "false") boolean force) {
        return ResponseEntity.ok(historyService.backfill(TipsProduct.validate(product), count, force));
    }

    /**
     * Backtest row-selection strategies on stored finalized draws.
     * Example: GET /api/admin/backtest/stryktipset?product=stryktipset&rows=128&minPayout=0&draws=true
     */
    @GetMapping("/backtest/stryktipset")
    public ResponseEntity<StryktipsetBacktestService.BacktestReport> backtestStryktipset(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(defaultValue = "128") int rows,
            @RequestParam(defaultValue = "0") double minPayout,
            @RequestParam(defaultValue = "2000,20000,100000") java.util.List<Integer> candidates,
            @RequestParam(name = "draws", defaultValue = "false") boolean includeDraws) {
        return ResponseEntity.ok(backtestService.run(TipsProduct.validate(product), rows, minPayout,
                candidates, includeDraws));
    }

    /**
     * Debug: returns the raw JSON response from football-data.org for a given competition.
     * Call: GET /api/admin/debug/football-data/PL
     */
    @GetMapping(value = "/debug/football-data/{code}", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> debugFootballData(@PathVariable String code) {
        String raw = footballDataClient.getMatchesRaw(code.toUpperCase(), footballDataConfig.getCurrentMatchday());
        return ResponseEntity.ok(raw);
    }

    /**
     * Run the full pipeline: fixtures → analysis → results → accuracy.
     */
    @PostMapping("/sync/all")
    public ResponseEntity<Map<String, Object>> syncAll() {
        int fixtures = fixtureService.syncUpcomingFixtures();
        int analyses = analysisService.generateWeekendAnalyses();
        int results = resultService.syncResults();
        int accuracy = accuracyService.evaluateAll();

        return ResponseEntity.ok(Map.of(
                "fixturesSynced", fixtures,
                "matchesAnalyzed", analyses,
                "resultsSynced", results,
                "matchesEvaluated", accuracy
        ));
    }
}
