package com.footballanalyzer.service.agent;

import com.footballanalyzer.model.entity.MatchAssessment;
import com.footballanalyzer.model.entity.StreckSnapshot;
import com.footballanalyzer.model.entity.SystemPick;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Saturday check: what changed since Friday. Pure code, the AI only adds notes in its report. */
public final class ChangeDetector {

    /** Assessment changes at least this big (pp) are shown even when the signs stay the same. */
    static final double ASSESSMENT_CHANGE_PP = 3;
    private static final String[] SIGNS = {"1", "X", "2"};

    private ChangeDetector() {}

    /** type: STRECK (moved more than the threshold), PICK (the optimizer now picks other signs) or ASSESSMENT. */
    public record Change(int matchNo, String type, String message, String from, String to) {}

    public static List<Change> detect(List<StreckSnapshot> fridayStreck, List<StreckSnapshot> saturdayStreck,
                                      List<MatchAssessment> fridayAssessments, List<MatchAssessment> saturdayAssessments,
                                      List<SystemPick> fridayPicks, List<SystemPick> saturdayPicks,
                                      double streckThresholdPp) {
        List<Change> changes = new ArrayList<>();
        for (StreckSnapshot sat : saturdayStreck) {
            int no = sat.getEventNumber();
            find(fridayStreck, no).ifPresent(fri -> {
                double[] a = fri.fractions(), b = sat.fractions();
                for (int i = 0; i < 3; i++) {
                    double delta = (b[i] - a[i]) * 100;
                    if (Math.abs(delta) > streckThresholdPp) {
                        changes.add(new Change(no, "STRECK", String.format(java.util.Locale.ROOT,
                                "Strecket på %s har gått från %.0f %% till %.0f %% (%+.0f).", SIGNS[i], a[i] * 100,
                                b[i] * 100, delta), String.format("%.0f", a[i] * 100), String.format("%.0f", b[i] * 100)));
                    }
                }
            });
        }
        for (MatchAssessment sat : saturdayAssessments) {
            int no = sat.getEventNumber();
            fridayAssessments.stream().filter(a -> a.getEventNumber() == no).findFirst().ifPresent(fri -> {
                double[] a = fri.probabilities(), b = sat.probabilities();
                double max = 0;
                int at = 0;
                for (int i = 0; i < 3; i++) {
                    if (Math.abs(b[i] - a[i]) > max) {
                        max = Math.abs(b[i] - a[i]);
                        at = i;
                    }
                }
                if (max * 100 >= ASSESSMENT_CHANGE_PP) {
                    changes.add(new Change(no, "ASSESSMENT", String.format(java.util.Locale.ROOT,
                            "Agentens chans för %s: %.0f %% → %.0f %%.%s", SIGNS[at], a[at] * 100, b[at] * 100,
                            sat.getAdjustmentReason() == null ? "" : " " + sat.getAdjustmentReason()),
                            fmt(a), fmt(b)));
                }
            });
        }
        for (SystemPick sat : saturdayPicks) {
            fridayPicks.stream().filter(p -> p.getEventNumber().equals(sat.getEventNumber())).findFirst()
                    .filter(fri -> !fri.getSigns().equals(sat.getSigns()))
                    .ifPresent(fri -> changes.add(new Change(sat.getEventNumber(), "PICK",
                            "Byt " + fri.getSigns() + " → " + sat.getSigns() + ".", fri.getSigns(), sat.getSigns())));
        }
        changes.sort((x, y) -> x.matchNo() != y.matchNo() ? x.matchNo() - y.matchNo() : order(x.type()) - order(y.type()));
        return changes;
    }

    private static int order(String type) {
        return switch (type) {
            case "PICK" -> 0;
            case "STRECK" -> 1;
            default -> 2;
        };
    }

    private static Optional<StreckSnapshot> find(List<StreckSnapshot> list, int no) {
        return list.stream().filter(s -> s.getEventNumber() == no).findFirst();
    }

    private static String fmt(double[] p) {
        return String.format(java.util.Locale.ROOT, "%.0f/%.0f/%.0f", p[0] * 100, p[1] * 100, p[2] * 100);
    }
}
