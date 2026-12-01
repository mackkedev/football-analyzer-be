package com.footballanalyzer.integration.gemini;

/**
 * Gemini answered with an HTTP error (quota, unknown model, bad key …). Carries a message meant for the user,
 * so the frontend can show what to fix instead of a generic "no response".
 */
public class GeminiApiException extends RuntimeException {

    private final int status;

    public GeminiApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }

    static GeminiApiException from(int status, String model, String body) {
        String message = switch (status) {
            case 429 -> "Gemini-kvoten är slut för API-nyckeln (429). Se förbrukningen på https://ai.dev/rate-limit — "
                    + "vänta tills kvoten fylls på, aktivera betalning i Google AI Studio, "
                    + "eller byt modell med miljövariabeln GEMINI_MODEL.";
            case 404 -> "Gemini-modellen '" + model + "' finns inte eller är inte tillgänglig för nyckeln (404). "
                    + "Byt modell med miljövariabeln GEMINI_MODEL.";
            case 401, 403 -> "Gemini nekade API-nyckeln (" + status + "). Kontrollera GEMINI_API_KEY.";
            default -> "Gemini svarade med fel " + status + ".";
        };
        String detail = googleMessage(body);
        return new GeminiApiException(status, detail != null ? message + " Google: " + detail : message);
    }

    /** Pulls error.message out of Google's JSON error body without a full parse. */
    private static String googleMessage(String body) {
        if (body == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(body);
        return m.find() ? m.group(1).replace("\\n", " ").trim() : null;
    }
}
