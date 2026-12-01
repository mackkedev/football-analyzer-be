package com.footballanalyzer.service.rowvalue;

import com.footballanalyzer.integration.claude.AIClient;
import com.footballanalyzer.integration.claude.ClaudeAIClient.RowReviewFinding;
import com.footballanalyzer.integration.claude.ClaudeAIClient.RowReviewResponse;
import com.footballanalyzer.integration.claude.ClaudeAIClient.RowReviewSuggestion;
import com.footballanalyzer.integration.svenskaspel.TipsProduct;
import com.footballanalyzer.service.rowvalue.RowSelectionService.MatchValue;
import com.footballanalyzer.service.rowvalue.RowSelectionService.RowSelection;
import com.footballanalyzer.service.rowvalue.RowSelectionService.RowSuggestion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Lets the AI look at a computed row selection and draw conclusions. The AI only gets a summary
 * (per-match coverage, probabilities, streck, AI research, payout profile, sample rows) and returns findings
 * with suggestions the user can apply — the rows themselves are always chosen by the model.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RowReviewService {

    private static final long[] PAYOUT_BUCKETS = {500_000, 1_000_000, 2_000_000, 5_000_000, Long.MAX_VALUE};
    private static final String[] BUCKET_LABELS = {"< 0,5 milj", "0,5–1 milj", "1–2 milj", "2–5 milj", "> 5 milj"};
    private static final Set<String> TYPES =
            Set.of("SET_PROBABILITIES", "ADD_SPIKE", "REMOVE_SPIKE", "SET_MIN_PAYOUT", "SET_ROWS", "NONE");

    public record RowReview(String product, int drawNumber, String verdict, String summary,
                            List<RowReviewFinding> findings) {}

    private final AIClient aiClient;

    public RowReview review(RowSelection selection) {
        if (selection.rows().isEmpty()) {
            throw new IllegalArgumentException("Inga rader att granska — räkna först.");
        }
        RowReviewResponse response = aiClient.reviewRowSelection(buildContext(selection));
        if (response == null) {
            throw new IllegalStateException("AI:n svarade inte — se backend-loggen.");
        }
        List<RowReviewFinding> findings = new ArrayList<>();
        if (response.getFindings() != null) {
            for (RowReviewFinding f : response.getFindings()) {
                if (f == null || f.getTitle() == null || f.getTitle().isBlank()) continue;
                if (f.getEventNumber() != null && (f.getEventNumber() < 1 || f.getEventNumber() > 13)) {
                    f.setEventNumber(null);
                }
                f.setSeverity(normaliseSeverity(f.getSeverity()));
                f.setSuggestion(sanitise(f.getSuggestion(), selection.spikes()));
                findings.add(f);
            }
        }
        String verdict = response.getVerdict() == null ? "OK" : response.getVerdict().trim().toUpperCase();
        if (!Set.of("STARK", "OK", "SVAG").contains(verdict)) verdict = "OK";
        return new RowReview(selection.product(), selection.drawNumber(), verdict, response.getSummary(), findings);
    }

    // ---------- Context for the AI ----------

    static String buildContext(RowSelection s) {
        StringBuilder sb = new StringBuilder();
        int n = s.rowsReturned();
        double payoutWeighted = s.rows().stream().mapToDouble(r -> r.probability() * r.estimatedPayout13()).sum();

        sb.append(String.format("%s omgång %d — granska denna radsamling%n%n",
                TipsProduct.displayName(s.product()), s.drawNumber()));

        sb.append("INSTÄLLNINGAR\n");
        sb.append(String.format("  Rader: %d valda (bad om %d) à 1 kr%n", n, s.rowsRequested()));
        sb.append(String.format("  Lägsta utdelning 13 rätt: %,d kr", s.minPayout13()));
        if (s.effectiveMinPayout13() != s.minPayout13()) {
            sb.append(String.format(" (lottad nivå denna beräkning: %,d kr)", s.effectiveMinPayout13()));
        }
        sb.append('\n');
        sb.append(String.format("  AI-vikt: %.0f %%%s%n", s.aiWeightUsed() * 100,
                s.aiWeightUsed() == 0 ? " (AI-analysen påverkar INTE sannolikheterna)" : ""));
        sb.append(String.format("  Variation: %.0f %%%n", s.variationUsed() * 100));
        if ("solo".equals(s.mode())) {
            sb.append("  Läge: ENSAM MED 13 — raderna är valda för högst chans att bli 13 rätt med ingen annan på "
                    + "samma rad, inte för högst chans till 13 rätt\n");
        }
        if (s.minAloneChance() > 0) {
            sb.append(String.format("  Krav: minst %.0f %% chans att vara ensam om raden går in%n",
                    s.minAloneChance() * 100));
        }
        sb.append(String.format("  Omsättning (uppskattad): %,d kr, andel till 13 rätt: %.1f %%%n",
                s.netSaleUsed(), s.pool13Fraction() * 100));
        if (s.excludedCount() > 0) {
            sb.append(String.format("  Rödmarkerade tecken: %d st, chans att inget av dem går in %.1f %%%n",
                    s.excludedCount(), s.excludedProbability() * 100));
        }
        if (s.spikeCount() > 0) {
            sb.append(String.format("  Spikar: %d st (%s), chans att alla sitter %.1f %%%n",
                    s.spikeCount(), s.spikes(), s.spikesProbability() * 100));
        }
        if (s.customCount() > 0) {
            sb.append(String.format("  Användarens egna procent i %d match(er) (markerade nedan)%n", s.customCount()));
        }

        sb.append("\nRESULTAT\n");
        sb.append(String.format("  Chans till 13 rätt: %.4f %% (1 på %,d)%s%n", s.probabilityOf13() * 100,
                Math.round(1 / Math.max(s.probabilityOf13(), 1e-12)),
                s.customCount() > 0 ? String.format(" — enligt modellen utan egna procent: %.4f %%",
                        s.modelProbabilityOf13() * 100) : ""));
        if (s.soloProbabilityOf13() > 0) {
            sb.append(String.format("  Chans att vara ENSAM med 13 rätt: %.4f %% (1 på %,d); om 13 rätt kommer är "
                            + "vi ensamma i %.0f %% av fallen%n", s.soloProbabilityOf13() * 100,
                    Math.round(1 / s.soloProbabilityOf13()), s.averageAloneChance() * 100));
        }
        sb.append(String.format("  Beräknad utdelning: %,d – %,d kr, trolig utdelning vid 13 rätt: %,d kr%n",
                s.lowestEstimatedPayout13(), s.highestEstimatedPayout13(),
                Math.round(payoutWeighted / Math.max(s.probabilityOf13(), 1e-12))));
        sb.append(String.format("  Förväntad 13-rättsvinst: %,d kr mot insats %,d kr%n", Math.round(payoutWeighted), n));
        sb.append("  Utdelningsprofil (rader / andel av chansen till 13 rätt):\n");
        long lower = 0;
        for (int b = 0; b < PAYOUT_BUCKETS.length; b++) {
            long lo = lower, hi = PAYOUT_BUCKETS[b];
            List<RowSuggestion> in = s.rows().stream()
                    .filter(r -> r.estimatedPayout13() >= lo && r.estimatedPayout13() < hi).toList();
            lower = hi;
            if (in.isEmpty()) continue;
            double chance = in.stream().mapToDouble(RowSuggestion::probability).sum();
            sb.append(String.format("    %-11s %5d rader, %4.0f %% av chansen%n",
                    BUCKET_LABELS[b], in.size(), chance / s.probabilityOf13() * 100));
        }

        sb.append("\nPER MATCH (1 / X / 2). Streck = odds% − folket% (positivt = understreckat)\n");
        for (int m = 0; m < s.matches().size(); m++) {
            MatchValue mv = s.matches().get(m);
            sb.append(String.format("%nMatch %d: %s – %s%n", mv.eventNumber(), mv.homeTeam(), mv.awayTeam()));
            char spike = s.spikes() != null && s.spikes().length() > m ? s.spikes().charAt(m) : '-';
            if (spike != '-') sb.append(String.format("  SPIK: %c%n", spike));
            String[] excludedParts = s.excluded() != null ? s.excluded().split(";", -1) : null;
            if (excludedParts != null && excludedParts.length > m && !excludedParts[m].equals("-")) {
                sb.append(String.format("  RÖDMARKERAT (användaren tror inte på, finns inte i någon rad): %s%n",
                        excludedParts[m]));
            }
            sb.append("  Odds %:        ").append(triple(mv.oddsProbability())).append('\n');
            if (mv.aiProbability() != null) {
                sb.append("  AI-analys %:   ").append(triple(mv.aiProbability())).append('\n');
            }
            sb.append("  Modell %:      ").append(triple(mv.modelProbability())).append('\n');
            if (mv.custom()) {
                sb.append("  ANVÄNDARENS %: ").append(triple(mv.probability())).append('\n');
            }
            sb.append("  Folket %:      ").append(triple(mv.publicShare())).append('\n');
            sb.append("  Streck:       ");
            for (int c = 0; c < 3; c++) {
                sb.append(String.format(" %s=%+.0f", RowValueCalculator.SIGNS[c],
                        (mv.oddsProbability()[c] - mv.publicShare()[c]) * 100));
            }
            sb.append('\n');
            int[] t = mv.timesInSelection();
            sb.append(String.format("  Andel av raderna: 1=%.0f %%  X=%.0f %%  2=%.0f %%%n",
                    pctOf(t[0], n), pctOf(t[1], n), pctOf(t[2], n)));
            if (mv.aiReasoning() != null && !mv.aiReasoning().isBlank()) {
                sb.append("  AI-analys: ").append(mv.aiReasoning().replace('\n', ' ')).append('\n');
            }
            if (mv.aiFactors() != null && !mv.aiFactors().isEmpty()) {
                sb.append("  Nyckelfaktorer: ").append(String.join("; ", mv.aiFactors())).append('\n');
            }
            if (mv.aiValueSigns() != null && !mv.aiValueSigns().isEmpty()) {
                sb.append("  Spelvärde för storvinst (AI-analysen): ").append(String.join(",", mv.aiValueSigns()));
                if (mv.aiValueNote() != null && !mv.aiValueNote().isBlank()) sb.append(" — ").append(mv.aiValueNote());
                sb.append('\n');
            }
        }

        sb.append("\nEXEMPEL PÅ RADER (match 1–13)\n  Mest troliga:\n");
        s.rows().stream().limit(5).forEach(r -> sb.append(rowLine(r)));
        sb.append("  Högst utdelning:\n");
        s.rows().stream().sorted(Comparator.comparingLong(RowSuggestion::estimatedPayout13).reversed())
                .limit(5).forEach(r -> sb.append(rowLine(r)));
        return sb.toString();
    }

    private static String triple(double[] p) {
        return String.format("%3.0f / %3.0f / %3.0f", p[0] * 100, p[1] * 100, p[2] * 100);
    }

    private static double pctOf(int count, int total) {
        return total == 0 ? 0 : 100.0 * count / total;
    }

    private static String rowLine(RowSuggestion r) {
        return String.format("    %s  chans 1 på %,d  utdelning %,d kr  ensam %.0f %%%n",
                r.row(), Math.round(1 / r.probability()), r.estimatedPayout13(), r.aloneChance() * 100);
    }

    // ---------- Validation of the AI's suggestions ----------

    private static String normaliseSeverity(String severity) {
        String s = severity == null ? "" : severity.trim().toUpperCase();
        return Set.of("HIGH", "MEDIUM", "LOW").contains(s) ? s : "MEDIUM";
    }

    /** Turns anything that can't be applied safely into NONE, so the UI only shows working buttons. */
    static RowReviewSuggestion sanitise(RowReviewSuggestion s, String spikes) {
        RowReviewSuggestion none = new RowReviewSuggestion();
        none.setType("NONE");
        if (s == null || s.getType() == null) return none;
        String type = s.getType().trim().toUpperCase();
        if (!TYPES.contains(type) || type.equals("NONE")) return none;
        s.setType(type);
        Integer ev = s.getEventNumber();
        boolean validMatch = ev != null && ev >= 1 && ev <= 13;
        String sign = s.getSign() == null ? null : s.getSign().trim().toUpperCase();
        char current = spikes != null && validMatch && spikes.length() == 13 ? spikes.charAt(ev - 1) : '-';

        switch (type) {
            case "SET_PROBABILITIES" -> {
                List<Double> p = s.getProbabilities();
                if (!validMatch || p == null || p.size() != 3
                        || p.stream().anyMatch(v -> v == null || v < 0) || p.stream().mapToDouble(Double::doubleValue).sum() <= 0) {
                    return none;
                }
                double sum = p.stream().mapToDouble(Double::doubleValue).sum();
                // Whole percent summing to 100, rounding remainder on the largest sign
                List<Double> scaled = new ArrayList<>(p.stream().map(v -> (double) Math.round(v / sum * 100)).toList());
                double diff = 100 - scaled.stream().mapToDouble(Double::doubleValue).sum();
                int maxIdx = 0;
                for (int i = 1; i < 3; i++) if (scaled.get(i) > scaled.get(maxIdx)) maxIdx = i;
                scaled.set(maxIdx, scaled.get(maxIdx) + diff);
                s.setProbabilities(scaled);
            }
            case "ADD_SPIKE" -> {
                if (!validMatch || sign == null || !Set.of("1", "X", "2").contains(sign)
                        || current == sign.charAt(0)) {
                    return none;
                }
                s.setSign(sign);
            }
            case "REMOVE_SPIKE" -> {
                if (!validMatch || current == '-') return none;
                s.setSign(String.valueOf(current));
            }
            case "SET_MIN_PAYOUT" -> {
                if (s.getValue() == null || s.getValue() < 0) return none;
            }
            case "SET_ROWS" -> {
                if (s.getValue() == null || s.getValue() < 1 || s.getValue() > RowSelectionService.MAX_ROWS) return none;
            }
            default -> { return none; }
        }
        if (s.getLabel() == null || s.getLabel().isBlank()) s.setLabel(defaultLabel(s));
        return s;
    }

    private static String defaultLabel(RowReviewSuggestion s) {
        return switch (s.getType()) {
            case "SET_PROBABILITIES" -> String.format("Sätt %.0f/%.0f/%.0f i match %d",
                    s.getProbabilities().get(0), s.getProbabilities().get(1), s.getProbabilities().get(2), s.getEventNumber());
            case "ADD_SPIKE" -> "Spika " + s.getSign() + " i match " + s.getEventNumber();
            case "REMOVE_SPIKE" -> "Ta bort spiken i match " + s.getEventNumber();
            case "SET_MIN_PAYOUT" -> String.format("Lägsta utdelning %,d kr", s.getValue());
            case "SET_ROWS" -> String.format("%d rader", s.getValue());
            default -> "";
        };
    }
}
