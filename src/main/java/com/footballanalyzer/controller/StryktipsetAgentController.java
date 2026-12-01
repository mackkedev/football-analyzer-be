package com.footballanalyzer.controller;

import com.footballanalyzer.integration.agent.AgentProviders.StreckValue;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.dto.AgentDtos.*;
import com.footballanalyzer.model.entity.AgentRun;
import com.footballanalyzer.service.agent.AgentViewService;
import com.footballanalyzer.service.agent.PublicBiasService;
import com.footballanalyzer.service.agent.StryktipsetAgentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stryktipset and Europatipset agent (MATCHIQ). Reading endpoints for the page, manual runs and manual streck import.
 * product = stryktipset (default) | europatipset where no round id says which. No login exists yet, so run/import
 * are open like the other admin endpoints.
 */
@RestController
@RequestMapping("/api/stryktipset")
@RequiredArgsConstructor
public class StryktipsetAgentController {

    private final StryktipsetAgentService agentService;
    private final AgentViewService viewService;
    private final PublicBiasService publicBiasService;

    @GetMapping("/rounds/latest")
    public ResponseEntity<?> latest(@RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return viewService.latest(product).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Ingen omgång än. Starta en körning med \"Kör analysen\"."));
    }

    @GetMapping("/rounds/{id}")
    public ResponseEntity<?> round(@PathVariable Long id) {
        return viewService.round(id).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Omgång " + id + " finns inte."));
    }

    @GetMapping("/rounds")
    public List<RoundSummary> rounds(@RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return viewService.rounds(product);
    }

    @GetMapping("/agent-runs/{id}")
    public ResponseEntity<?> run(@PathVariable Long id) {
        return viewService.run(id).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Körning " + id + " finns inte."));
    }

    /** {id} = a round id, or "current" for the product's round this week. kind = FULL | CHECK | SETTLE. */
    @PostMapping("/rounds/{id}/run")
    public ResponseEntity<?> startRun(@PathVariable String id, @RequestParam(defaultValue = "FULL") String kind,
                                      @RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        AgentRun.Kind k;
        try {
            k = AgentRun.Kind.valueOf(kind.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("kind måste vara FULL, CHECK eller SETTLE.");
        }
        Long roundId = "current".equalsIgnoreCase(id) ? null : parseId(id);
        try {
            AgentRun run = agentService.startManual(product, roundId, k);
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(new RunStarted(run.getId(), run.getDrawId(), run.getKind().name(), run.getStatus().name()));
        } catch (StryktipsetAgentService.RunInProgress e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage(), "runId", e.runId));
        }
    }

    /** Manual streck: CSV ("nr;1;X;2" per line) as text, or JSON [{matchNo, s1, sX, s2}] in percent. */
    @PostMapping(value = "/rounds/{id}/streck", consumes = {MediaType.TEXT_PLAIN_VALUE, "text/csv"})
    public Map<String, Object> importStreckCsv(@PathVariable Long id, @RequestBody String csv) {
        return imported(agentService.importStreck(id, StryktipsetAgentService.parseCsv(csv)).size());
    }

    @PostMapping(value = "/rounds/{id}/streck", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> importStreckJson(@PathVariable Long id, @RequestBody List<StreckInput> rows) {
        List<StreckValue> values = rows.stream().map(r -> new StreckValue(r.matchNo(), r.s1(), r.sX(), r.s2())).toList();
        return imported(agentService.importStreck(id, values).size());
    }

    /** The agent's coupon as the file Svenska Spel accepts ("Stryktipset"/"Europatipset", then "E,1,X,2,…" per row). */
    @GetMapping(value = "/rounds/{id}/coupon-file", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<?> couponFile(@PathVariable Long id, @RequestParam(defaultValue = "FULL") String kind) {
        RoundView round = viewService.round(id).orElse(null);
        if (round == null) return notFound("Omgång " + id + " finns inte.");
        ProposalView proposal = "CHECK".equalsIgnoreCase(kind) ? round.check() : round.system();
        if (proposal == null) return notFound("Ingen kupong för omgången.");
        String name = round.productKey() + "-" + round.drawNumber() + ("CHECK".equalsIgnoreCase(kind) ? "-kontroll" : "") + ".txt";
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                .body(agentService.couponFile(proposal.id()));
    }

    /** The rows actually submitted to Svenska Spel: the same file, or one row per line ("1X21…"). */
    @PostMapping(value = "/rounds/{id}/played", consumes = {MediaType.TEXT_PLAIN_VALUE, "text/csv"})
    public PlayedView uploadPlayed(@PathVariable Long id, @RequestBody String content,
                                   @RequestHeader(value = "X-File-Name", required = false) String fileName) {
        String name = fileName == null ? null : java.net.URLDecoder.decode(fileName, java.nio.charset.StandardCharsets.UTF_8);
        return viewService.played(agentService.uploadPlayed(id, name, content));
    }

    /** The agent's recent post-mortems. */
    @GetMapping("/lessons")
    public List<LessonView> lessons(@RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return viewService.lessons(product);
    }

    /** The agent's coupon for the current draw as inputs for "Kupong & rader" (same engine, same rows). */
    @GetMapping("/agent-frame")
    public ResponseEntity<?> agentFrame(@RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return viewService.agentFrame(TipsProduct.validate(product)).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound("Agenten har ingen kupong för den aktuella omgången än."));
    }

    /** Where Svenska folket is historically wrong: how often signs came in per streck level. */
    @GetMapping("/public-bias")
    public PublicBiasService.Bias publicBias(@RequestParam(defaultValue = TipsProduct.STRYKTIPSET) String product) {
        return publicBiasService.bias(agentService.product(product));
    }

    private static Map<String, Object> imported(int count) {
        return Map.of("imported", count, "source", "MANUAL",
                "message", count + " matcher importerade. Används vid nästa körning (inom 24 timmar).");
    }

    private static Long parseId(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Ogiltigt omgångs-id: " + id);
        }
    }

    private static ResponseEntity<?> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", message));
    }
}
