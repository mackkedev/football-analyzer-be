package com.footballanalyzer.integration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * Logs token usage and estimated cost for every AI call, plus running totals per provider since startup.
 * Prices come from config (USD per million tokens); when they aren't set only tokens are logged.
 */
@Slf4j
@Component
public class AiUsageTracker {

    private static final class Totals {
        final AtomicLong calls = new AtomicLong();
        final AtomicLong inputTokens = new AtomicLong();
        final AtomicLong outputTokens = new AtomicLong();
        final DoubleAdder costUsd = new DoubleAdder();
    }

    private final Map<String, Totals> totals = new ConcurrentHashMap<>();

    /**
     * @param inputTokens  tokens sent (prompt)
     * @param outputTokens tokens billed as output, including any thinking tokens
     * @param priceInput   USD per million input tokens, or null if unknown
     * @param priceOutput  USD per million output tokens, or null if unknown
     */
    public void record(String provider, String model, String operation, long inputTokens, long outputTokens,
                       Double priceInput, Double priceOutput) {
        boolean priced = priceInput != null && priceOutput != null;
        double cost = priced ? (inputTokens * priceInput + outputTokens * priceOutput) / 1_000_000 : 0;

        Totals t = totals.computeIfAbsent(provider, p -> new Totals());
        long calls = t.calls.incrementAndGet();
        long totalIn = t.inputTokens.addAndGet(inputTokens);
        long totalOut = t.outputTokens.addAndGet(outputTokens);
        t.costUsd.add(cost);

        if (priced) {
            log.info("AI usage [{} {} {}]: in={} out={} tokens, ≈ ${} | totalt sedan start: {} anrop, in={} out={}, ≈ ${}",
                    provider, model, operation, inputTokens, outputTokens, String.format("%.4f", cost),
                    calls, totalIn, totalOut, String.format("%.4f", t.costUsd.sum()));
        } else {
            log.info("AI usage [{} {} {}]: in={} out={} tokens (pris ej konfigurerat) | totalt sedan start: {} anrop, in={} out={}",
                    provider, model, operation, inputTokens, outputTokens, calls, totalIn, totalOut);
        }
    }
}
