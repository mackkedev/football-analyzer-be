package com.footballanalyzer.scheduler;

import com.footballanalyzer.config.AgentProperties;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.model.entity.AgentRun;
import com.footballanalyzer.service.agent.AgentProducts;
import com.footballanalyzer.service.agent.StryktipsetAgentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The agents' week (Europe/Stockholm, cron from matchiq.agent.products.<product>.cron.*). Stryktipset: Friday 21:00
 * full analysis, Saturday 12:00 check, Sunday 10:00 settlement. Europatipset (weekend round only): Saturday 18:00,
 * Sunday 11:00, Monday 10:00. ShedLock makes each run execute once even with several instances.
 * <p>
 * Catch-up: when the computer sleeps through a run, Java's timer doesn't count the sleep and fires hours late (or
 * after spelstopp). So every five minutes the latest due time of each run is checked, and a run that was missed
 * and still makes sense is started. The cron methods go through the same check, so a late timer that fires after
 * the catch-up has run doesn't run the same thing again.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StryktipsetAgentScheduler {

    static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");
    /** How far back a missed run is caught up. Longer gaps are left alone (the analysis would be stale anyway). */
    static final Duration CATCH_UP_WINDOW = Duration.ofHours(36);
    /** A run that fails (e.g. results not out yet) is retried at most this often, and this many times. */
    private static final Duration RETRY_AFTER = Duration.ofHours(1);
    private static final int MAX_ATTEMPTS = 4;

    private final StryktipsetAgentService agentService;
    private final AgentProperties props;
    private final AgentProducts products;

    /** (product, kind, due) → attempts so far and when the last one started. */
    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();

    /** (product, kind, due) → when it was last found not needed; rechecked after RETRY_AFTER, not every 5 minutes. */
    private final Map<String, LocalDateTime> notNeeded = new ConcurrentHashMap<>();

    private record Attempts(int count, LocalDateTime last) {}

    @Scheduled(cron = "${matchiq.agent.products.stryktipset.cron.full}", zone = "Europe/Stockholm")
    @SchedulerLock(name = "stryktipset-agent-full", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void fullAnalysis() {
        runIfDue(TipsProduct.STRYKTIPSET, AgentRun.Kind.FULL);
    }

    @Scheduled(cron = "${matchiq.agent.products.stryktipset.cron.check}", zone = "Europe/Stockholm")
    @SchedulerLock(name = "stryktipset-agent-check", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void saturdayCheck() {
        runIfDue(TipsProduct.STRYKTIPSET, AgentRun.Kind.CHECK);
    }

    @Scheduled(cron = "${matchiq.agent.products.stryktipset.cron.settle}", zone = "Europe/Stockholm")
    @SchedulerLock(name = "stryktipset-agent-settle", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void settle() {
        runIfDue(TipsProduct.STRYKTIPSET, AgentRun.Kind.SETTLE);
    }

    @Scheduled(cron = "${matchiq.agent.products.europatipset.cron.full}", zone = "Europe/Stockholm")
    @SchedulerLock(name = "europatipset-agent-full", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void europaFullAnalysis() {
        runIfDue(TipsProduct.EUROPATIPSET, AgentRun.Kind.FULL);
    }

    @Scheduled(cron = "${matchiq.agent.products.europatipset.cron.check}", zone = "Europe/Stockholm")
    @SchedulerLock(name = "europatipset-agent-check", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void europaCheck() {
        runIfDue(TipsProduct.EUROPATIPSET, AgentRun.Kind.CHECK);
    }

    @Scheduled(cron = "${matchiq.agent.products.europatipset.cron.settle}", zone = "Europe/Stockholm")
    @SchedulerLock(name = "europatipset-agent-settle", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void europaSettle() {
        runIfDue(TipsProduct.EUROPATIPSET, AgentRun.Kind.SETTLE);
    }

    /** Every five minutes: start runs that were missed (computer asleep or backend down at the time). */
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT1M")
    @SchedulerLock(name = "agent-catch-up", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void catchUp() {
        for (String product : products.keys()) {
            // FULL first: a catch-up analysis also covers the check
            for (AgentRun.Kind kind : new AgentRun.Kind[]{AgentRun.Kind.FULL, AgentRun.Kind.CHECK, AgentRun.Kind.SETTLE}) {
                runIfDue(product, kind);
            }
        }
    }

    private void runIfDue(String product, AgentRun.Kind kind) {
        try {
            ZonedDateTime now = ZonedDateTime.now(STOCKHOLM);
            ZonedDateTime due = lastDue(cron(product, kind), now, CATCH_UP_WINDOW);
            if (due == null) return;
            // Stored run times are JVM-local (LocalDateTime.now())
            LocalDateTime dueLocal = due.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
            String key = product + "/" + kind + "/" + due.toLocalDateTime();
            LocalDateTime nowLocal = LocalDateTime.now();
            LocalDateTime checked = notNeeded.get(key);
            if (checked != null && checked.plus(RETRY_AFTER).isAfter(nowLocal)) return;
            if (!agentService.isMissed(product, kind, dueLocal)) {
                notNeeded.put(key, nowLocal);
                return;
            }

            Attempts a = attempts.get(key);
            if (a != null && (a.count() >= MAX_ATTEMPTS || a.last().plus(RETRY_AFTER).isAfter(nowLocal))) return;
            attempts.put(key, new Attempts(a == null ? 1 : a.count() + 1, nowLocal));

            boolean late = Duration.between(due, now).compareTo(Duration.ofMinutes(10)) > 0;
            log.info("=== SCHEDULED: {} agent {} (due {}{}) ===", product, kind, due.toLocalDateTime(),
                    late ? ", catching up" : "");
            AgentRun run = agentService.runScheduled(product, kind);
            log.info("{} agent {} finished: run {} {}", product, kind, run.getId(), run.getStatus());
        } catch (Exception e) {
            log.error("{} agent {} could not start: {}", product, kind, e.getMessage());
        }
    }

    private String cron(String product, AgentRun.Kind kind) {
        AgentProperties.Cron c = props.product(product).getCron();
        return switch (kind) {
            case FULL -> c.getFull();
            case CHECK -> c.getCheck();
            case SETTLE -> c.getSettle();
        };
    }

    /** The latest time the cron fired at or before now, within the window; null if none (or the cron is invalid). */
    static ZonedDateTime lastDue(String cron, ZonedDateTime now, Duration window) {
        CronExpression expression;
        try {
            expression = CronExpression.parse(cron);
        } catch (Exception e) {
            return null;
        }
        ZonedDateTime last = null;
        ZonedDateTime t = expression.next(now.minus(window));
        while (t != null && !t.isAfter(now)) {
            last = t;
            t = expression.next(t);
        }
        return last;
    }
}
