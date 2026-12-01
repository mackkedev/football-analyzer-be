package com.footballanalyzer.controller;

import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.dto.Dtos.StryktipsetDrawDto;
import com.footballanalyzer.repository.StryktipsetDrawRepository;
import com.footballanalyzer.service.DtoMapper;
import com.footballanalyzer.service.rowvalue.RowReviewService;
import com.footballanalyzer.service.rowvalue.RowSelectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Read endpoints for Svenska Spel 13-match pools.
 * All endpoints accept ?product=stryktipset|europatipset (default stryktipset).
 */
@RestController
@RequestMapping("/api/stryktipset")
@RequiredArgsConstructor
public class StryktipsetController {

    private final StryktipsetDrawRepository drawRepository;
    private final DtoMapper mapper;
    private final RowSelectionService rowSelectionService;
    private final RowReviewService rowReviewService;
    private final com.footballanalyzer.service.pool.PoolAnalysisMemory poolMemory;
    private final com.footballanalyzer.service.agent.StryktipsetAgentService agentService;

    @GetMapping("/current")
    public ResponseEntity<StryktipsetDrawDto> getCurrentDraw(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return drawRepository.findCurrent(TipsProduct.validate(product))
                .map(mapper::toStryktipsetDrawDto)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/draw/{drawNumber}")
    public ResponseEntity<StryktipsetDrawDto> getDrawByNumber(
            @PathVariable Integer drawNumber,
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return drawRepository.findByProductAndDrawNumber(TipsProduct.validate(product), drawNumber)
                .map(mapper::toStryktipsetDrawDto)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * Rows for the current draw whose estimated 13-rätt payout is at least minPayout, most likely first.
     * Example: GET /api/stryktipset/rows?product=europatipset&rows=1280&minPayout=400000
     */
    @GetMapping("/rows")
    public ResponseEntity<RowSelectionService.RowSelection> getRows(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(defaultValue = "1280") int rows,
            @RequestParam(defaultValue = "400000") long minPayout,
            @RequestParam(required = false) Long netSale,
            @RequestParam(defaultValue = "0.25") double aiWeight,
            @RequestParam(defaultValue = "0") double variation,
            @RequestParam(required = false) Long seed,
            @RequestParam(required = false) String spikes,
            @RequestParam(required = false) String customProbabilities,
            @RequestParam(defaultValue = "likely") String mode,
            @RequestParam(defaultValue = "0") double minAloneChance,
            @RequestParam(required = false) String excluded) {
        return ResponseEntity.ok(rowSelectionService.select(TipsProduct.validate(product), rows, minPayout, netSale, aiWeight, variation, seed, spikes, customProbabilities,
                RowSelectionService.Mode.parse(mode), minAloneChance, excluded));
    }

    /**
     * Same selection as /rows, downloaded as a Svenska Spel "egna rader" text file.
     * registerPlayed=true also saves the rows as the coupon you submitted for the draw (settled on Sunday next to
     * the Stryktipset agent's coupon). It replaces an earlier registration for the same draw.
     */
    @GetMapping(value = "/rows/export", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> exportRows(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(defaultValue = "1280") int rows,
            @RequestParam(defaultValue = "400000") long minPayout,
            @RequestParam(required = false) Long netSale,
            @RequestParam(defaultValue = "0.25") double aiWeight,
            @RequestParam(defaultValue = "0") double variation,
            @RequestParam(required = false) Long seed,
            @RequestParam(required = false) String spikes,
            @RequestParam(required = false) String customProbabilities,
            @RequestParam(defaultValue = "likely") String mode,
            @RequestParam(defaultValue = "0") double minAloneChance,
            @RequestParam(required = false) String excluded,
            @RequestParam(defaultValue = "false") boolean registerPlayed) {
        String validated = TipsProduct.validate(product);
        RowSelectionService.RowSelection selection = rowSelectionService.select(validated, rows, minPayout, netSale, aiWeight, variation, seed, spikes, customProbabilities,
                RowSelectionService.Mode.parse(mode), minAloneChance, excluded);
        String filename = String.format("%s-%d-%drader-min%dkr%s.txt",
                validated, selection.drawNumber(), selection.rowsReturned(), minPayout,
                "solo".equals(selection.mode()) ? "-ensam" : "value".equals(selection.mode()) ? "-varde" : "");
        String file = rowSelectionService.toSvenskaSpelFile(selection);
        boolean registered = false;
        if (registerPlayed) {
            var draw = drawRepository.findByProductAndDrawNumber(validated, selection.drawNumber());
            if (draw.isPresent()) {
                agentService.uploadPlayed(draw.get().getId(), filename, file);
                registered = true;
            }
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Registered-Played", String.valueOf(registered))
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, "Content-Disposition, X-Registered-Played")
                .body(file);
    }

    /**
     * AI review of the same selection as /rows (pass the seed of the shown result to review exactly those rows).
     * Returns conclusions and suggestions the user can apply; the rows are not changed.
     */
    @PostMapping("/rows/review")
    public ResponseEntity<RowReviewService.RowReview> reviewRows(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(defaultValue = "1280") int rows,
            @RequestParam(defaultValue = "400000") long minPayout,
            @RequestParam(required = false) Long netSale,
            @RequestParam(defaultValue = "0.25") double aiWeight,
            @RequestParam(defaultValue = "0") double variation,
            @RequestParam(required = false) Long seed,
            @RequestParam(required = false) String spikes,
            @RequestParam(required = false) String customProbabilities,
            @RequestParam(defaultValue = "likely") String mode,
            @RequestParam(defaultValue = "0") double minAloneChance,
            @RequestParam(required = false) String excluded) {
        RowSelectionService.RowSelection selection = rowSelectionService.select(TipsProduct.validate(product),
                rows, minPayout, netSale, aiWeight, variation, seed, spikes, customProbabilities,
                RowSelectionService.Mode.parse(mode), minAloneChance, excluded);
        return ResponseEntity.ok(rowReviewService.review(selection));
    }

    /** How the AI did on recent played draws and what it concluded (the same lessons it is shown). */
    @GetMapping("/learnings")
    public ResponseEntity<List<com.footballanalyzer.service.pool.PoolAnalysisMemory.DrawLearning>> getLearnings(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product,
            @RequestParam(defaultValue = "10") int limit) {
        return ResponseEntity.ok(poolMemory.recentLearnings(TipsProduct.validate(product),
                Math.max(1, Math.min(limit, 50))));
    }

    @GetMapping("/history")
    public ResponseEntity<List<StryktipsetDrawDto>> getHistory(
            @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        List<StryktipsetDrawDto> draws = drawRepository
                .findAllByProductOrderByDrawNumberDesc(TipsProduct.validate(product)).stream()
                .map(mapper::toStryktipsetDrawDto)
                .toList();
        return ResponseEntity.ok(draws);
    }
}
