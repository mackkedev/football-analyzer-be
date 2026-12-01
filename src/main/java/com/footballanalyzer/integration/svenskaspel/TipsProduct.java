package com.footballanalyzer.integration.svenskaspel;


import java.util.Set;

/**
 * Svenska Spel 13-match pool products that share the same draw API and format.
 */
public final class TipsProduct {

    public static final String STRYKTIPSET = "stryktipset";
    public static final String EUROPATIPSET = "europatipset";

    private static final Set<String> SUPPORTED = Set.of(STRYKTIPSET, EUROPATIPSET);

    private TipsProduct() {}

    /** Normalises and validates a product name; throws 400 for unknown products. */
    public static String validate(String product) {
        String normalised = product == null ? STRYKTIPSET : product.trim().toLowerCase();
        if (!SUPPORTED.contains(normalised)) {
            throw new IllegalArgumentException(
                    "Unknown product '" + product + "'. Supported: " + SUPPORTED);
        }
        return normalised;
    }

    /** The real product behind a stored product name: "stryktipset-mock" (the example round) is "stryktipset". */
    public static String base(String product) {
        if (product == null) return STRYKTIPSET;
        String p = product.trim().toLowerCase();
        return p.endsWith("-mock") ? p.substring(0, p.length() - "-mock".length()) : p;
    }

    public static String displayName(String product) {
        return EUROPATIPSET.equals(base(product)) ? "Europatipset" : "Stryktipset";
    }
}
