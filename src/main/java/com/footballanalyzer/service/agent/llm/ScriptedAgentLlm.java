package com.footballanalyzer.service.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.*;

/**
 * A simulated agent for running the whole flow without an API key (mock profile). It goes through the same tools as
 * the real model, in a fixed order, and makes a simple rule-based adjustment for absences in the team news
 * (at most ±4 pp). It never invents numbers: everything comes from the tool results in the conversation.
 */
public class ScriptedAgentLlm implements AgentLlm {

    public static final String MODEL = "simulerad agent (ingen API-nyckel)";
    private static final Locale SV = Locale.forLanguageTag("sv-SE");
    private static final double MAX_SHIFT_PP = 4;

    private final ObjectMapper objectMapper;
    private int callCounter;

    public ScriptedAgentLlm(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String model() {
        return MODEL;
    }

    @Override
    public synchronized LlmTurn next(String systemPrompt, List<LlmMessage> conversation, List<ToolSpec> tools) {
        Map<String, List<JsonNode>> results = toolResults(conversation);

        // Next step = the first one not done yet
        if (!results.containsKey("get_round")) {
            return tools("Jag börjar med mina lärdomar och veckans kupong.",
                    List.of(call("get_lessons", obj()), call("get_round", obj())));
        }
        JsonNode round = results.get("get_round").get(0);
        if (!results.containsKey("get_odds")) {
            List<ToolCall> calls = new ArrayList<>();
            for (JsonNode m : round.path("matches")) {
                int no = m.path("matchNo").asInt();
                calls.add(call("get_odds", obj().put("matchNo", no)));
                calls.add(call("get_streck", obj().put("matchNo", no)));
                calls.add(call("get_team_news", obj().put("team", m.path("home").asText())));
                calls.add(call("get_team_news", obj().put("team", m.path("away").asText())));
            }
            return tools("Hämtar odds, streck och lagnyheter för alla matcher.", calls);
        }
        if (!results.containsKey("save_assessment")) {
            List<ToolCall> calls = new ArrayList<>();
            for (JsonNode m : round.path("matches")) calls.add(call("save_assessment", assess(m, results)));
            return tools("Sparar bedömningarna.", calls);
        }
        if (!results.containsKey("build_coupon")) {
            long floor = round.path("payoutFloorMinKr").asLong(50_000);
            if (buildAttempts > 0) {
                // The first frame failed: widest frame at the lowest floor
                return tools("Ramen gav inga rader – bygger om utan spikar och rödmarkeringar på lägsta golvet.",
                        List.of(call("build_coupon", frame(floor, false, results, round))));
            }
            return tools("Bygger den reducerade kupongen.",
                    List.of(call("build_coupon", frame(Math.max(floor, DEFAULT_FLOOR), true, results, round))));
        }
        if (!results.containsKey("save_report")) {
            return tools("Sparar rapporten.", List.of(call("save_report", report(round, results))));
        }
        JsonNode coupon = last(results, "build_coupon");
        return new LlmTurn(String.format(SV, "Klart. %d rader, golv %,d kr, chans till 13 rätt 1 på %,d.",
                coupon.path("rows").asInt(), coupon.path("payoutFloorKr").asLong(), coupon.path("oneIn").asLong()),
                List.of(), "end_turn", 0, 0, null);
    }

    /** Payout floor the simulated agent aims for. */
    static final long DEFAULT_FLOOR = 100_000;

    /**
     * Frame rules: spik a sign with at least 62 % chance and value ratio ≥ 0.95 (at most 2); rödmarkera a sign with
     * under 15 % chance that the public over-plays (value under 0.8), at most 4.
     */
    private ObjectNode frame(long floor, boolean withRules, Map<String, List<JsonNode>> results, JsonNode round) {
        ArrayNode spikes = objectMapper.createArrayNode();
        ArrayNode excluded = objectMapper.createArrayNode();
        List<String> reasons = new ArrayList<>();
        if (withRules) {
            for (JsonNode m : round.path("matches")) {
                int no = m.path("matchNo").asInt();
                JsonNode s = find(results.get("get_streck"), n -> n.path("matchNo").asInt() == no);
                JsonNode a = find(lastSaveInputs, n -> n.path("matchNo").asInt() == no);
                if (s == null || a == null) continue;
                double[] p = {a.path("p1").asDouble(), a.path("pX").asDouble(), a.path("p2").asDouble()};
                double[] st = {s.path("streck").path("1").asDouble(), s.path("streck").path("X").asDouble(),
                        s.path("streck").path("2").asDouble()};
                String[] labels = {"1", "X", "2"};
                for (int c = 0; c < 3; c++) {
                    double value = p[c] / Math.max(st[c], 0.5);
                    if (spikes.size() < 2 && p[c] >= 62 && value >= 0.95) {
                        spikes.addObject().put("matchNo", no).put("sign", labels[c]);
                        reasons.add("spik " + no + ":" + labels[c]);
                        break;
                    }
                }
                boolean spiked = false;
                for (JsonNode sp : spikes) spiked |= sp.path("matchNo").asInt() == no;
                if (spiked) continue;
                for (int c = 0; c < 3; c++) {
                    double value = p[c] / Math.max(st[c], 0.5);
                    if (excluded.size() < 4 && p[c] < 15 && value < 0.8) {
                        excluded.addObject().put("matchNo", no).put("signs", labels[c]);
                        reasons.add("rödmarkerar " + no + ":" + labels[c]);
                        break;
                    }
                }
            }
        }
        buildAttempts++;
        ObjectNode out = obj().put("payoutFloor", floor).put("strategy", "VALUE");
        out.set("spikes", spikes);
        out.set("excluded", excluded);
        out.put("reason", reasons.isEmpty()
                ? "Bred ram utan spikar: raderna väljs efter chans × utdelning över golvet."
                : "Regelbaserad ram (" + String.join(", ", reasons) + "); raderna väljs efter chans × utdelning.");
        return out;
    }

    private int buildAttempts;

    private ObjectNode assess(JsonNode match, Map<String, List<JsonNode>> results) {
        int no = match.path("matchNo").asInt();
        String home = match.path("home").asText();
        String away = match.path("away").asText();
        JsonNode odds = find(results.get("get_odds"), n -> n.path("matchNo").asInt() == no);
        JsonNode market = odds == null ? null : odds.path("marketProbability");
        double m1 = market == null ? 33.3 : market.path("1").asDouble();
        double mx = market == null ? 33.4 : market.path("X").asDouble();
        double m2 = market == null ? 33.3 : market.path("2").asDouble();

        JsonNode homeNews = find(results.get("get_team_news"), n -> home.equals(n.path("team").asText()));
        JsonNode awayNews = find(results.get("get_team_news"), n -> away.equals(n.path("team").asText()));
        boolean unknown = homeNews == null || awayNews == null || !homeNews.path("known").asBoolean()
                || !awayNews.path("known").asBoolean() || (odds != null && odds.path("uncertain").asBoolean());
        int homeOut = homeNews == null ? 0 : homeNews.path("absences").size();
        int awayOut = awayNews == null ? 0 : awayNews.path("absences").size();

        // Absences weaken a side: 1.5 pp per player, at most ±4 pp, moved between the two teams' win signs
        double shift = unknown ? 0 : Math.max(-MAX_SHIFT_PP, Math.min(MAX_SHIFT_PP, (awayOut - homeOut) * 1.5));
        shift = Math.max(-(m1 - 1), Math.min(m2 - 1, shift));
        double p1 = round1(m1 + shift);
        double p2 = round1(m2 - shift);
        double px = round1(100 - p1 - p2);

        String reason = "";
        if (shift != 0) {
            List<String> parts = new ArrayList<>();
            if (homeOut > 0) parts.add(home + " saknar " + names(homeNews));
            if (awayOut > 0) parts.add(away + " saknar " + names(awayNews));
            reason = String.join("; ", parts) + ".";
        }
        String summary;
        if (unknown) {
            summary = "Lagnyheter saknas för minst ett av lagen, så marknadens sannolikhet behålls.";
        } else if (shift == 0) {
            summary = "Inga nyheter som flyttar bedömningen; marknadens sannolikhet gäller.";
        } else {
            summary = (shift > 0 ? home : away) + " stärks något av frånvaron i motståndarlaget.";
        }
        return obj().put("matchNo", no).put("p1", p1).put("pX", px).put("p2", p2)
                .put("adjustmentReason", reason).put("summary", summary).put("uncertain", unknown);
    }

    private ObjectNode report(JsonNode round, Map<String, List<JsonNode>> results) {
        JsonNode coupon = last(results, "build_coupon");
        List<double[]> streck = new ArrayList<>();
        List<double[]> probs = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        for (JsonNode m : round.path("matches")) {
            int no = m.path("matchNo").asInt();
            JsonNode s = find(results.get("get_streck"), n -> n.path("matchNo").asInt() == no);
            JsonNode a = find(lastInputs("save_assessment"), n -> n.path("matchNo").asInt() == no);
            if (s == null || a == null) continue;
            streck.add(new double[]{s.path("streck").path("1").asDouble(), s.path("streck").path("X").asDouble(),
                    s.path("streck").path("2").asDouble()});
            probs.add(new double[]{a.path("p1").asDouble(), a.path("pX").asDouble(), a.path("p2").asDouble()});
            numbers.add(no);
        }
        record Sign(int matchNo, String sign, double p, double s) {
            double value() { return p / Math.max(s, 0.5); }
        }
        List<Sign> signs = new ArrayList<>();
        String[] labels = {"1", "X", "2"};
        for (int i = 0; i < numbers.size(); i++) {
            for (int c = 0; c < 3; c++) signs.add(new Sign(numbers.get(i), labels[c], probs.get(i)[c], streck.get(i)[c]));
        }
        ArrayNode best = objectMapper.createArrayNode();
        signs.stream().filter(s -> s.p() >= 20).sorted(Comparator.comparingDouble(Sign::value).reversed()).limit(3)
                .forEach(s -> best.addObject().put("matchNo", s.matchNo()).put("sign", s.sign())
                        .put("note", String.format(Locale.ROOT, "%.0f %% chans mot %.0f %% streck.", s.p(), s.s())));
        ArrayNode over = objectMapper.createArrayNode();
        signs.stream().filter(s -> s.s() >= 45).sorted(Comparator.comparingDouble(Sign::value)).limit(3)
                .forEach(s -> over.addObject().put("matchNo", s.matchNo()).put("sign", s.sign())
                        .put("note", String.format(Locale.ROOT, "%.0f %% streckat men %.0f %% chans.", s.s(), s.p())));
        ArrayNode watch = objectMapper.createArrayNode();
        for (JsonNode a : lastInputs("save_assessment")) {
            if (a.path("uncertain").asBoolean()) {
                watch.addObject().put("matchNo", a.path("matchNo").asInt())
                        .put("note", "Osäkra uppgifter – kontrollera laguppställningen före spelstopp.");
            } else if (!a.path("adjustmentReason").asText().isBlank()) {
                watch.addObject().put("matchNo", a.path("matchNo").asInt()).put("note", a.path("adjustmentReason").asText());
            }
        }
        String headline = coupon == null ? "Kupongen är byggd."
                : String.format(SV, "%d rader med beräknad utdelning %,d–%,d kr vid 13 rätt (chans 1 på %,d).",
                coupon.path("rows").asInt(), coupon.path("estimatedPayoutMinKr").asLong(),
                coupon.path("estimatedPayoutMaxKr").asLong(), coupon.path("oneIn").asLong());
        ObjectNode out = obj().put("headline", headline);
        out.set("bestValue", best);
        out.set("overstreckade", over);
        out.set("watchlist", watch);
        return out;
    }

    // ---- conversation helpers ----

    private List<JsonNode> lastSaveInputs = List.of();

    private List<JsonNode> lastInputs(String tool) {
        return "save_assessment".equals(tool) ? lastSaveInputs : List.of();
    }

    /** Successful tool results per tool name, in order. Also remembers the latest save_assessment inputs. */
    private Map<String, List<JsonNode>> toolResults(List<LlmMessage> conversation) {
        Map<String, ToolCall> callsById = new HashMap<>();
        Map<String, List<JsonNode>> out = new HashMap<>();
        List<JsonNode> saves = new ArrayList<>();
        for (LlmMessage m : conversation) {
            if (m instanceof AssistantTurn a && a.turn().toolCalls() != null) {
                for (ToolCall c : a.turn().toolCalls()) {
                    callsById.put(c.id(), c);
                    if (c.name().equals("save_assessment")) saves.add(c.input());
                }
            }
            if (m instanceof ToolResults r) {
                for (ToolResult res : r.results()) {
                    ToolCall c = callsById.get(res.toolCallId());
                    if (c == null || res.isError()) continue;
                    try {
                        out.computeIfAbsent(c.name(), k -> new ArrayList<>()).add(objectMapper.readTree(res.content()));
                    } catch (Exception ignored) {
                        // not JSON: not needed by the script
                    }
                }
            }
        }
        lastSaveInputs = saves;
        return out;
    }

    private static JsonNode find(List<JsonNode> nodes, java.util.function.Predicate<JsonNode> p) {
        if (nodes == null) return null;
        return nodes.stream().filter(p).findFirst().orElse(null);
    }

    private static JsonNode last(Map<String, List<JsonNode>> results, String tool) {
        List<JsonNode> list = results.get(tool);
        return list == null || list.isEmpty() ? null : list.get(list.size() - 1);
    }

    private static String names(JsonNode news) {
        List<String> out = new ArrayList<>();
        news.path("absences").forEach(a -> out.add(a.asText().split(" \\(")[0].split(" –")[0]));
        return String.join(", ", out);
    }

    private ObjectNode obj() {
        return objectMapper.createObjectNode();
    }

    private ToolCall call(String name, JsonNode input) {
        return new ToolCall("sim_" + (++callCounter), name, input);
    }

    private static LlmTurn tools(String text, List<ToolCall> calls) {
        return new LlmTurn(text, calls, "tool_use", 0, 0, null);
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
