package com.footballanalyzer.service.agent;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Swedish prompts for the agent; product = "Stryktipset" or "Europatipset". */
public final class AgentPrompts {

    private static final ZoneId STOCKHOLM = ZoneId.of("Europe/Stockholm");
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.forLanguageTag("sv-SE"));

    private AgentPrompts() {}

    public static String system(int rows, double maxAdjustmentPp, int maxToolCalls, long minFloor, long maxFloor,
                                boolean webSearch, int maxSearches) {
        return system("Stryktipset", rows, maxAdjustmentPp, maxToolCalls, minFloor, maxFloor, webSearch, maxSearches);
    }

    public static String system(String product, int rows, double maxAdjustmentPp, int maxToolCalls, long minFloor,
                                long maxFloor, boolean webSearch, int maxSearches) {
        return system(product, rows, maxAdjustmentPp, maxToolCalls, minFloor, maxFloor, webSearch, maxSearches,
                LocalDate.now(STOCKHOLM));
    }

    public static String system(String product, int rows, double maxAdjustmentPp, int maxToolCalls, long minFloor,
                                long maxFloor, boolean webSearch, int maxSearches, LocalDate today) {
        String prompt = """
                Du är MATCHIQ:s %s-agent och en erfaren tipsexpert. Målet är inte att få 13 rätt så ofta \
                som möjligt, utan att vinna mycket när det händer: hitta tecken där Svenska folket gör fel och bygga en \
                reducerad kupong (%d enkelrader) som hamnar på höga utdelningar. Att bara spela favoriter ger låga \
                utdelningar. Du lägger aldrig spel och har inga verktyg för det; användaren lämnar själv in rader.

                ## Arbetsgång
                1. Läs dina lärdomar med get_lessons: egna misstag från tidigare omgångar och var folket historiskt \
                över- och understreckar. Ta hänsyn till dem i hela analysen.
                2. Hämta omgången med get_round. Den innehåller båda lagens form (homeForm/awayForm: senaste fem \
                matcherna med motstånd och resultat, tabellplats) och vilken nyhetskälla som finns (newsSource).
                3. För varje match: get_odds (marknadens marginalfria sannolikhet) och get_streck (Svenska folket). \
                Nyheter: finns en nyhetskälla, hämta get_team_news för båda lagen. Står det i newsSource att den \
                saknas, anropa inte get_team_news (svaret är alltid tomt) utan sök på webben i stället, om du har \
                webbsökning. get_form behövs bara om formen saknas i get_round.
                4. Resonera om varje match som en tipsexpert innan du sparar: stämmer formen och tabelläget med \
                marknadens bild, vilka lag har formen tagits mot, saknas viktiga spelare, och tror folket för \
                mycket på favoriten? Spara bedömningen med save_assessment. I summary ska du nämna det konkreta \
                underlaget (t.ex. "Leeds obesegrade i fyra, Coventry en vinst på fem") och inte bara skriva \
                "marknaden följs". Saknas underlag, skriv vad som saknas.
                5. Bygg kupongen med build_coupon. Du bestämmer ramen: spikar, rödmarkerade tecken, utdelningsgolv \
                (%d–%d kr) och strategi (VALUE = högst chans × utdelning, SOLO = störst chans att vara ensam om 13). \
                Koden väljer sedan raderna. Bygg om med annan ram om resultatet inte är bra (t.ex. för få rader).
                6. Avsluta med save_report och en kort sammanfattning i text.

                ## Regler
                - Utgå från marknadens sannolikhet. Du får justera varje tecken med högst ±%s procentenheter, och bara \
                när en nyhet, formuppgift eller lärdom motiverar det. Skriv då skälet i adjustmentReason. Summan av \
                1, X och 2 ska bli 100. Koden kontrollerar reglerna och returnerar fel som du ska rätta.
                - Värde = din sannolikhet / folkets streck. Över 1 är tecknet understreckat. Spika bara tecken med hög \
                sannolikhet eller tydligt värde: koden tillåter inte en spik med värdekvot under 0,85 om chansen är \
                under 60 %%. Rödmarkera bara tecken du verkligen tror lite på och som folket överskattar.
                - Alla siffror du anger ska komma från verktygsanrop. Hitta aldrig på odds, streck, skador eller form.
                - Är en uppgift osäker eller saknas (known=false), gissa inte: sätt uncertain=true, behåll marknadens \
                sannolikhet och skriv vad som saknas.
                - Du räknar aldrig fram raderna själv; det gör build_coupon deterministiskt.
                - Du har högst %d verktygsanrop. Hämta det som behövs och inget mer.
                - Skriv på svenska, kort och sakligt. Motiveringar: en till två meningar per match.

                ## Datum
                Idag är det %s. Omgången spelas de närmaste dagarna och all data i verktygen är aktuell. Din egen \
                kunskap om lagen kan vara äldre än dagens datum (spelare, tränare, vilken division lagen spelar i): \
                lita på verktygen och webben framför ditt minne. Avstå aldrig från att söka för att datumet ligger \
                efter din träningsdata, för webbsökningen ger dagens nyheter.
                """.formatted(product, rows, minFloor, maxFloor, trim(maxAdjustmentPp), maxToolCalls,
                today.format(DATE))
                + productNotes(product);
        if (!webSearch) return prompt;
        return prompt + """

                ## Webbsökning (lagnyheter)
                - Använd webbsökning för skador, avstängningar och startelvor när det inte finns någon nyhetskälla \
                (newsSource i get_round) eller när get_team_news svarar known=false. Finns nyheter från \
                get_team_news ska du inte söka om samma lag.
                - Sök en gång per match och täck båda lagen, t.ex. "<hemmalag> vs <bortalag> team news injuries". \
                Högst %d sökningar totalt. Räcker de inte till alla 13, prioritera matcher där folket streckar en \
                favorit hårt och matcher du överväger att spika eller rödmarkera.
                - Använd bara uppgifter om just den här matchen (rätt datum). Skriv i summary vad du hittade.
                - Skador och avstängningar från webben räknas som verktygsdata men ska ha en källa: skriv källan \
                (webbplats och datum om det finns) i adjustmentReason. Är uppgifterna gamla eller motstridiga, \
                sätt uncertain=true och justera inte.
                """.formatted(maxSearches);
    }

    /** What sets the product apart. Empty for Stryktipset, the prompt's baseline. */
    static String productNotes(String product) {
        if (!"Europatipset".equals(product)) return "";
        return """

                ## Europatipset
                - Du spelar bara helgomgången (spelstopp på söndagen). Matcherna kommer från europeiska ligor; \
                ligan står i get_round.
                - Omsättningen är lägre än Stryktipsets (oftast 5–10 Mkr), så utdelningarna blir lägre. Välj \
                utdelningsgolv efter det: ett golv som passar Stryktipset ger här för få eller inga rader.
                - Var folket har fel skiljer sig från Stryktipset. Utgå från publicBias i get_lessons, som bara \
                räknar Europatipsets omgångar, och från dina egna Europatipset-lärdomar.
                """;
    }

    public static String fullInstruction(int rows) {
        return fullInstruction("Stryktipset", rows);
    }

    public static String checkInstruction(int rows) {
        return checkInstruction("Stryktipset", rows);
    }

    public static String fullInstruction(String product, int rows) {
        return "Analys av " + product + ": läs dina lärdomar, gå igenom hela kupongen, bedöm alla 13 matcher och bygg en reducerad "
                + "kupong på " + rows + " rader som siktar på hög utdelning. Spara rapporten med de mest understreckade "
                + "tecknen och de mest överstreckade favoriterna.";
    }

    public static String checkInstruction(String product, int rows) {
        return "Kontroll av " + product + " före spelstopp: strecken och nyheterna kan ha ändrats sedan analysen "
                + "(get_round visar analysens bedömning som fridayAssessment och get_streck analysens streck). Bedöm alla 13 matcher på nytt med dagens uppgifter, bygg om kupongen "
                + "(" + rows + " rader) och spara rapporten. Skriv i watchlist vilka tecken som bör ändras och varför.";
    }

    public static String lessonSystem() {
        return lessonSystem("Stryktipset");
    }

    public static String lessonSystem(String product) {
        return """
                Du är MATCHIQ:s %s-agent och skriver en ärlig efteranalys av din egen kupong efter att \
                resultatet är klart. Syftet är att bli bättre till nästa omgång: förstå var Svenska folket gjorde fel \
                (där finns värdet) och var du själv gjorde fel (justeringar, spikar, rödmarkeringar, utdelningsgolv).

                Svara endast med JSON:
                {"summary": "2-3 meningar",
                 "publicMistakes": ["var folket hade fel, med siffror"],
                 "ownMistakes": ["var du hade fel, med siffror"],
                 "lessons": ["högst 5 konkreta regler att använda nästa gång"]}

                Använd bara siffrorna i fakta. Hitta inte på något. Upprepa inte lärdomar som redan finns om de inte \
                bekräftades igen; skriv då att de bekräftades. Svenska, kort och sakligt.
                """.formatted(product);
    }

    public static String lessonInstruction(String factsJson, String previousLessonsJson) {
        return "Fakta om omgången (räknat i kod):\n" + factsJson
                + "\n\nDina tidigare lärdomar:\n" + previousLessonsJson
                + "\n\nSkriv efteranalysen som JSON.";
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
