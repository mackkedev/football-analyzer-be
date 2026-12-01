package com.footballanalyzer.service.odds;

import java.text.Normalizer;
import java.util.*;

/**
 * Matches team names between providers, e.g. football-data "FC Bayern München" ↔ The Odds API "Bayern Munich",
 * "Brighton &amp; Hove Albion FC" ↔ "Brighton and Hove Albion". Names become token sets without accents, club
 * prefixes/suffixes and founding years; a few common aliases are folded together.
 */
public final class TeamNameMatcher {

    private TeamNameMatcher() {}

    /** Tokens that say nothing about which club it is. */
    private static final Set<String> GENERIC = Set.of(
            "fc", "afc", "cf", "sc", "ac", "as", "ss", "ssc", "us", "club", "calcio", "de", "del", "la", "the", "and",
            "of", "cd", "ud", "rcd", "sd", "rc", "tsg", "fsv", "vfl", "vfb", "sv", "bv", "bsc");

    /** Different spellings of the same token. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("munich", "munchen"),
            Map.entry("man", "manchester"),
            Map.entry("utd", "united"),
            Map.entry("nottm", "nottingham"),
            Map.entry("wolves", "wolverhampton"),
            Map.entry("spurs", "tottenham"),
            Map.entry("inter", "internazionale"),
            Map.entry("milano", "milan"),
            Map.entry("gladbach", "monchengladbach"),
            Map.entry("cologne", "koln"),
            Map.entry("koeln", "koln"),
            Map.entry("muenchen", "munchen"),
            Map.entry("sheff", "sheffield"),
            Map.entry("wed", "wednesday"));

    /** "1. FSV Mainz 05" → {mainz}; "Brighton & Hove Albion FC" → {brighton, hove, albion}. */
    public static Set<String> tokens(String name) {
        if (name == null) return Set.of();
        String s = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        s = s.toLowerCase(Locale.ROOT).replace("&", " and ").replace("ß", "ss");
        Set<String> out = new LinkedHashSet<>();
        for (String t : s.split("[^a-z0-9]+")) {
            if (t.isEmpty() || GENERIC.contains(t) || t.chars().allMatch(Character::isDigit)) continue;
            out.add(ALIASES.getOrDefault(t, t));
        }
        // A name of only generic tokens ("AC") would never match; keep what was there
        if (out.isEmpty()) {
            for (String t : s.split("[^a-z0-9]+")) if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    /**
     * Similarity in 0..2: overlap coefficient (shared tokens / smaller set) plus Jaccard as tie-break, so
     * "AC Milan" is closer to "AC Milan" (2.0) than to "Inter Milan" (1.5).
     */
    public static double similarity(String a, String b) {
        Set<String> x = tokens(a), y = tokens(b);
        if (x.isEmpty() || y.isEmpty()) return 0;
        // Shared tokens. A single letter also counts as an abbreviation ("Sheffield W" = Sheffield Wednesday, not
        // United), but only next to a whole shared token, so "Sheffield W" never matches Wolverhampton Wanderers.
        Set<String> unused = new HashSet<>(y);
        List<String> rest = new ArrayList<>();
        int shared = 0;
        for (String t : x) {
            if (unused.remove(t)) shared++;
            else rest.add(t);
        }
        if (shared == 0) return 0;
        for (String t : rest) {
            Optional<String> hit = unused.stream().filter(u -> abbreviates(t, u)).findFirst();
            if (hit.isPresent()) {
                unused.remove(hit.get());
                shared++;
            }
        }
        int union = x.size() + y.size() - shared;
        return (double) shared / Math.min(x.size(), y.size()) + (double) shared / union;
    }

    /** "w" ↔ "wednesday": one token is a single letter and the other starts with it. */
    private static boolean abbreviates(String a, String b) {
        return (a.length() == 1 && b.length() > 1 && b.charAt(0) == a.charAt(0))
                || (b.length() == 1 && a.length() > 1 && a.charAt(0) == b.charAt(0));
    }

    /** Smallest per-team similarity for two names to count as the same team (half the tokens shared). */
    public static final double MIN_TEAM_SIMILARITY = 0.5;

    /**
     * Score for an event (home/away) against a fixture (home/away), or -1 when either team doesn't match.
     * Home must match home and away match away.
     */
    public static double fixtureScore(String eventHome, String eventAway, String fixtureHome, String fixtureAway) {
        double h = similarity(eventHome, fixtureHome);
        double a = similarity(eventAway, fixtureAway);
        return h < MIN_TEAM_SIMILARITY || a < MIN_TEAM_SIMILARITY ? -1 : h + a;
    }
}
