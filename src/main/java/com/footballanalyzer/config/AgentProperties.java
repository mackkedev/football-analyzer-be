package com.footballanalyzer.config;

import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.Map;

/** Settings for the Stryktipset agent (matchiq.agent.* in application.yml). */
@Data
@Configuration
@ConfigurationProperties(prefix = "matchiq.agent")
public class AgentProperties {

    /** ANTHROPIC_API_KEY (falls back to CLAUDE_API_KEY). */
    private String apiKey;
    private String model = "claude-sonnet-5-5";
    private long maxTokens = 8000;
    /** low | medium | high | xhigh | max */
    private String effort = "low";
    /** Max tool calls per run; the run is aborted beyond this. */
    private int maxToolCalls = 80;
    /** Max estimated cost per run in USD (from token usage); the run is aborted beyond this. */
    private double maxCostUsd = 0.5;
    private double priceInputPerMtok = 2.0;
    private double priceOutputPerMtok = 10.0;
    /** Per product (stryktipset, europatipset): coupon size, payout floor bounds, turnover fallback and schedule. */
    private Map<String, Product> products = defaultProducts();
    /** Post-mortems of this many recent rounds are shown to the agent before a new analysis. */
    private int lessonRounds = 6;
    /** The agent may move each sign at most this many percentage points from the market. */
    private double maxAdjustmentPp = 5;
    /** Saturday check flags streck that moved more than this (percentage points) since Friday. */
    private double streckMoveThresholdPp = 5;
    /** Without an API key, run a scripted simulated agent instead of failing (mock profile). */
    private boolean allowSimulatedLlm = false;
    private WebSearch webSearch = new WebSearch();

    @Data
    public static class Product {
        /** Rows in the coupon = its cost in SEK (1 kr per row). */
        private int budgetSek = 512;
        /** The agent picks the coupon's payout floor (min estimated 13-rätt payout per row) within these bounds. */
        private long minPayoutFloor = 50_000;
        private long maxPayoutFloor = 1_000_000;
        /** Turnover assumed when no history exists (e.g. a fresh database). */
        private long defaultNetSaleSek = 25_000_000;
        private Cron cron = new Cron();
    }

    /** Settings of a product; "stryktipset-mock" (the example round) uses stryktipset's. */
    public Product product(String product) {
        String key = TipsProduct.base(product);
        Product p = products.get(key);
        if (p == null) throw new IllegalArgumentException("Agenten finns inte för produkten '" + product + "'.");
        return p;
    }

    private static Map<String, Product> defaultProducts() {
        Map<String, Product> map = new LinkedHashMap<>();
        map.put(TipsProduct.STRYKTIPSET, new Product());
        Product europa = new Product();
        europa.setBudgetSek(192);
        europa.setMinPayoutFloor(15_000);
        europa.setMaxPayoutFloor(300_000);
        europa.setDefaultNetSaleSek(7_000_000);
        europa.getCron().setFull("0 0 18 * * SAT");
        europa.getCron().setCheck("0 0 11 * * SUN");
        europa.getCron().setSettle("0 0 10 * * MON");
        map.put(TipsProduct.EUROPATIPSET, europa);
        return map;
    }

    /**
     * Claude's web search as a fallback for team news: the agent may only search when get_team_news has no data
     * (known=false). Searches are billed per search on top of tokens and count towards max-cost-usd.
     */
    @Data
    public static class WebSearch {
        private boolean enabled = true;
        /** Max searches per model turn (the API's max_uses). */
        private long maxUsesPerTurn = 8;
        /** Max searches per run; after that the tool is no longer offered. Separate from max-tool-calls. */
        private int maxPerRun = 20;
        /** USD per search (Anthropic list price 10 USD per 1000). */
        private double pricePerSearchUsd = 0.01;
    }

    @Data
    public static class Cron {
        private String full = "0 0 21 * * FRI";
        private String check = "0 0 12 * * SAT";
        private String settle = "0 0 10 * * SUN";
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.startsWith("${");
    }
}
