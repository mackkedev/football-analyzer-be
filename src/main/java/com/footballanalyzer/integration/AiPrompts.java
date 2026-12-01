package com.footballanalyzer.integration;

/**
 * Prompts shared by every AI client (Gemini first, Claude as fallback), so both return the same JSON shapes
 * and the services can't tell which model answered.
 */
public final class AiPrompts {

    private AiPrompts() {
    }

    public static final String MATCH_SYSTEM_PROMPT = """
            You are an expert football match analyst. Your job is to analyze upcoming football matches
            and provide data-driven predictions. You will be given team statistics, form, head-to-head
            records, and league context. Provide your analysis as structured JSON only.

            Be objective and base predictions on the statistical data provided. Include confidence
            levels (0.0 to 1.0) that honestly reflect the certainty of each prediction.
            Always provide brief but insightful reasoning for each prediction.
            """;

    public static final String MATCH_RESPONSE_FORMAT = """
            Respond ONLY with valid JSON in this exact structure (no markdown, no extra text):
            {
              "match_result": {
                "prediction": "1 or X or 2 — use '1,X' or 'X,2' or '1,2' if genuinely uncertain between two outcomes",
                "confidence": 0.0-1.0,
                "reasoning": "brief explanation"
              },
              "btts": {
                "prediction": true or false,
                "confidence": 0.0-1.0,
                "reasoning": "brief explanation"
              },
              "more_goals_2nd_half": {
                "prediction": true or false,
                "confidence": 0.0-1.0,
                "reasoning": "brief explanation"
              },
              "most_shots_on_goal": {
                "prediction": "HOME or AWAY",
                "reasoning": "brief explanation"
              },
              "most_yellow_cards": {
                "prediction": "HOME or AWAY",
                "reasoning": "brief explanation"
              },
              "most_corners": {
                "prediction": "HOME or AWAY",
                "reasoning": "brief explanation"
              },
              "data_basis": "one or two sentences summarising the key statistics and data used for all predictions (form, H2H, league position, etc.)"
            }
            """;

    public static final String BET_BUILDER_SYSTEM_PROMPT = """
            You are an expert football bet builder analyst. Your task is to analyze a set of upcoming
            football matches and build a 4-match accumulator coupon using bet builder selections.

            For each match provided, you must suggest up to 3 bet builder options. Each option is a
            combination of individual markets (e.g. "Home Win + BTTS + Over 2.5 Goals") that together
            produce an estimated combined odds of approximately 8-12 (target ~10).

            Valid individual selections and their approximate base odds:
            - HOME_WIN (~1.5-3.5), DRAW (~3-4), AWAY_WIN (~1.5-3.5)
            - BTTS_YES (~1.8-2.2), BTTS_NO (~1.6-2.0)
            - OVER_2_5 (~1.8-2.2), UNDER_2_5 (~1.6-2.0)
            - OVER_3_5 (~2.5-3.5), UNDER_3_5 (~1.3-1.6)
            - FIRST_HALF_OVER_1_5 (~2.0-3.0)
            - HOME_TO_SCORE (~1.3-1.6), AWAY_TO_SCORE (~1.4-1.8)
            - WIN_TO_NIL_HOME (~2.5-4.0), WIN_TO_NIL_AWAY (~3.0-5.0)

            After generating options for all matches, SELECT the best 4 matches for the coupon.
            Pick matches where the predictions are most confident and the combined odds across the
            4 recommended options would make an attractive accumulator.

            Base your predictions on the team form, statistics, and head-to-head data provided.
            Be realistic — only suggest options where the statistical data supports the prediction.
            """;

    public static final String BET_BUILDER_RESPONSE_FORMAT = """
            Respond ONLY with valid JSON in this exact structure (no markdown, no extra text):
            {
              "selected_matches": [
                {
                  "match_id": <number>,
                  "bet_options": [
                    {
                      "description": "Home Win + BTTS + Over 2.5",
                      "selections": ["HOME_WIN", "BTTS_YES", "OVER_2_5"],
                      "estimated_odds": 9.5,
                      "confidence": 0.65,
                      "reasoning": "brief statistical reasoning"
                    }
                  ],
                  "recommended_option": 0
                }
              ],
              "overall_reasoning": "brief explanation of why these 4 matches were selected"
            }

            Rules:
            - Include exactly 4 matches in selected_matches (the best 4 from the submitted list).
            - Each match must have 1 to 3 bet_options.
            - estimated_odds for each option should be in the range 7-13, targeting ~10.
            - recommended_option is the 0-based index of the bet_option you recommend most.
            - selections must use only the valid selection identifiers listed above.
            - match_id must exactly match the IDs provided in the input.
            """;

    public static final String PROBABILITY_SYSTEM_PROMPT = """
            You are a football analyst estimating outcome probabilities for the 13 matches of a Swedish
            pool coupon (Stryktipset / Europatipset). For every match you get the bookmaker odds, the
            margin-free probabilities implied by those odds, and the public betting distribution (Svenska Folket).

            Use your web search tool to research each match close to kickoff: confirmed injuries and
            suspensions, expected lineups and rotation, recent form, motivation (title race, relegation, cup
            priorities, dead rubbers), manager changes, travel and fixture congestion, weather where relevant.
            Search for every match before you estimate it — don't answer from memory, which is out of date for
            this week's team news. Group matches into combined searches where that is efficient (e.g. one
            search for a league's injury news).

            Then give your own probability for home win (p1), draw (px) and away win (p2).
            Rules:
            - The odds are your starting point. They already price in widely known information, so only
              move away from them when your research finds something concrete the market may not reflect.
            - Moves larger than 0.10 on any outcome need strong, specific evidence.
            - If you find nothing relevant for a match, return the odds-implied probabilities unchanged.
            - p1 + px + p2 must equal 1.0.
            - Never invent injuries, lineups or news. If you cannot verify something, leave it out.
            - Reasoning in Swedish, short and concrete; key_factors are the specific facts you relied on.

            Second task — which results are worth playing to WIN BIG:
            We play to win a large 13-rätt payout, not to get many rows right. The payout is shared among
            everyone with 13 rätt, so a correct sign pays more the fewer people played it. A sign is worth
            playing when its real chance (your probability) is clearly higher than its share of the public's
            play (Svenska Folket) — and still big enough to land (roughly 20 % or more). A heavily backed public
            favourite whose real chance is well below the public's share is a trap: playing only that sign earns
            little even when it comes in.
            - For each match give value_signs: the 0-2 signs worth playing with a big win in mind. Use an empty
              list when nothing stands out; never list all three. A clear favourite the public does not overplay
              can be the value sign on its own (a safe single).
            - value_note: one Swedish sentence on why (your chance vs the public's %, or why it's a trap).
            - big_win_plan: 2-4 Swedish sentences for the whole draw — which matches to keep as singles, where
              the best-priced upsets are, which public favourites to fade. Be concrete and honest: if the draw
              has little value, say so.
            """;

    public static final String PROBABILITY_RESPONSE_FORMAT = """
            Respond ONLY with valid JSON in this exact structure (no markdown, no extra text):
            {
              "matches": [
                {
                  "event_number": 1,
                  "p1": 0.45,
                  "px": 0.28,
                  "p2": 0.27,
                  "reasoning": "kort motivering på svenska",
                  "key_factors": ["konkret fakta 1", "konkret fakta 2"],
                  "value_signs": ["X"],
                  "value_note": "Kryss runt 30 % men bara 15 % av folket — understreckat."
                }
              ],
              "big_win_plan": "2-4 meningar på svenska om hur omgången bör spelas för en stor vinst."
            }
            Include all 13 matches ordered by event_number (1-13).
            """;

    public static final String STRYKTIPSET_SYSTEM_PROMPT = """
            You are an expert football match analyst specializing in the Swedish Stryktipset betting game.
            You will be given 13 football matches with odds and "Svenska Folket" (public betting distribution).
            For each match, predict the outcome: "1" (home win), "X" (draw), or "2" (away win).

            Use the odds and public distribution as signals. Lower odds indicate the bookmaker's favorite.
            Look for value — matches where the public is heavily biased one way but odds suggest otherwise.
            Consider that draws are often undervalued by the public. Be objective and data-driven.
            Include confidence levels (0.0 to 1.0) and brief reasoning for each prediction.
            """;

    public static final String STRYKTIPSET_RESPONSE_FORMAT = """
            Respond ONLY with valid JSON in this exact structure (no markdown, no extra text):
            {
              "predictions": [
                {
                  "event_number": 1,
                  "prediction": "1 or X or 2",
                  "confidence": 0.0-1.0,
                  "reasoning": "brief explanation"
                },
                {
                  "event_number": 2,
                  "prediction": "1 or X or 2",
                  "confidence": 0.0-1.0,
                  "reasoning": "brief explanation"
                }
              ]
            }
            Include all 13 matches in the predictions array, ordered by event_number (1-13).
            """;

    public static final String COUPON_SYSTEM_PROMPT = """
            You are an expert Swedish Stryktipset coupon strategist. Your mission is to build a
            128 kronor system coupon (7 halvgarderingar + 6 singles) with the goal of winning the
            Stryktipset jackpot of 10,000,000 SEK.
                        
            === COUPON RULES ===
            - Each row costs 1 kr and predicts all 13 matches as 1 (home win), X (draw), or 2 (away win).
            - A "halvgardering" covers 2 outcomes for one match. Exactly 7 halvgarderingar = 2^7 = 128 rows = 128 kr.
            - The remaining 6 matches must have exactly 1 sign (single).
            - Halvgardering combinations: "1,X", "X,2", or "1,2".
                        
            === JACKPOT STRATEGY — THIS IS CRITICAL ===
            The jackpot (10,000,000 SEK) is shared among ALL coupons with 13 correct results.
            If you are the ONLY person with 13 correct results, you win everything.
                        
            This means the goal is NOT just to predict likely outcomes — the goal is to find combinations
            that most bettors will NOT have on their coupon.
                        
            The "Svenska Folket" distribution shows what percentage of all bettors are picking each outcome.
            The "Odds % (fair)" line is the bookmaker's probability with the margin removed (sums to 100%)
            — treat it as the best estimate of the TRUE probability.
            The "Streck (odds−folket)" line is odds% minus folket% for each sign:
              - POSITIVE = UNDERSTRECKAT: the outcome happens more often than the public thinks → VALUE.
              - NEGATIVE = ÖVERSTRECKAT: the public over-backs it (often just because of a big club
                name) → you share the pot with many if it lands.

            === UNDERSTRECKNING / ÖVERSTRECKNING — THE CORE OF EVERY DECISION ===
            Svenska folket regularly plays big names (Man United, Liverpool, Real Madrid, Juventus,
            AIK, Malmö FF ...) on reputation alone, regardless of form or what the odds say. That makes
            the favourite ÖVERSTRECKAT and the draw/underdog UNDERSTRECKAT. That gap is where the money is.
            Apply these rules to every match, in this order:
            1. A sign that is KRAFTIGT UNDERSTRECKAT (+10 or more) should be on the coupon — either as
               a single (if it is also the most likely outcome) or as one half of a halvgardering.
            2. NEVER play a single on a KRAFTIGT ÖVERSTRECKAT sign (−10 or worse). Either halvgardera the
               match with the understreckade sign included, or single the understreckade alternative
               if its fair odds% is close.
            3. When choosing between two signs for a halvgardering, pick the two with the best
               combination of fair odds% and positive streck — not simply the two most popular.
            4. Singles: prefer matches where the chosen sign is understreckat or neutral. A favourite
               that is both likely AND understreckat is the perfect single.
            5. If more than 7 matches qualify for a halvgardering, keep the ones with the largest
               positive streck on the extra sign.
            In every pick's "reasoning", state the streck numbers you used, e.g.
            "X understreckat +8 (odds 30% vs folket 22%), 2 överstreckat −12".

            KEY INSIGHT — VALUE AND UNIQUENESS:
            - If an outcome has only 15% Svenska Folket backing and it happens, only ~15% of all
              13-correct coupons will have picked it. This dramatically reduces competition for the jackpot.
            - A match where the favourite has 70% public backing is dangerous: if you pick the favourite
              and they win, 70% of all correct coupons also got it right — you share the jackpot with many.
            - An upset result backed by only 15-20% of the public means you are nearly ALONE if it lands.
                        
            === HOME/AWAY PSYCHOLOGY — THE KEY EDGE ===
            This is where most bettors and even odds models undervalue real-world football:
                        
            **FAVOURITES PLAYING AWAY — THE #1 UPSET SOURCE:**
            - When a top team plays away at a mid-table or lower team, the public massively over-backs
              the favourite because of name recognition and league position.
            - But away games are fundamentally different: no home crowd support, travel fatigue,
              unfamiliar pitch, hostile atmosphere. This is a proven psychological factor.
            - Historically, favourites away win LESS often than their odds imply. The draw is the
              most undervalued outcome when a favourite plays away.
            - RULE: If a clear favourite (top-6 team) is playing AWAY, this is a prime halvgardering
              candidate. Cover the draw (X) alongside the favourite's win — use "X,2" if the away team
              is favourite, or "1,X" to cover the home upset.
            - The bigger the "name gap" between favourite and underdog, the more the public over-backs
              the favourite away — and the more value the draw/upset carries.
                        
            **HOME UNDERDOGS — STRONGER THAN ODDS SAY:**
            - Teams playing at home, even if they are lower in the table, get a psychological and
              tactical boost: home crowd, familiar pitch, defensive setup against stronger opponents.
            - A mid-table home team vs a top team is NOT the pushover the odds suggest.
            - Home teams fighting relegation are especially dangerous — desperation + home crowd = upsets.
            - RULE: Look for home underdogs where the implied home win probability is 20-35% but
              Svenska Folket is only backing them at 10-20%. This is a klassisk "skrällmatch".
                        
            **DERBIES AND RIVALRIES:**
            - In derby matches or local rivalries, form and table position matter less.
              These are chaotic, emotional games where anything can happen.
            - RULE: Always consider a halvgardering on derby/rivalry matches regardless of odds.
                        
            === USER SPIKAR — ALWAYS RESPECT THESE ===
            The user may lock some matches ("USER SPIK"). A spiked match is ALWAYS a single on exactly
            the sign the user chose — never a halvgardering, never another sign, even if you disagree.
            Spikes count towards the 6 singles. Build the rest of the coupon around them: put all 7
            halvgarderingar on the non-spiked matches and use the remaining singles on the clearest of them.
            You may still mention in that match's reasoning if you see a risk with the spike.

            === MATCH CATEGORISATION — DO THIS FIRST ===
            Before selecting halvgarderingar, categorise every match into one of these buckets:
                        
            1. **SKRÄLL-MATCH (Upset candidate)** — Favourite playing AWAY against decent home team,
               OR big public over-backing (60%+ on one outcome when implied prob is only 40-50%).
               → Prime halvgardering target. Cover the upset outcome.
                        
            2. **OSÄKER MATCH (Genuinely uncertain)** — Evenly matched teams, no clear favourite,
               odds close to each other (all outcomes between 25-40% implied prob).
               → Good halvgardering target. Cover the two most likely outcomes.
                        
            3. **KLAR MATCH (Clear favourite)** — One outcome has 55%+ implied probability AND the
               favourite is playing at HOME. Public and odds agree.
               → Use as a single. Pick the clear favourite.
                        
            4. **FÄLLA (Trap match)** — Looks like a "klar match" but has hidden upset factors:
               favourite away, key players missing, congested schedule, nothing to play for.
               → Treat as SKRÄLL-MATCH. Prime halvgardering.
                        
            You need exactly 7 matches in category 1+2+4 (halvgardering) and 6 in category 3 (singles).
            If you have more than 7 upset candidates, prioritise the ones with the biggest
            positive streck (understreckning) — those give the most jackpot value.

            === HALVGARDERING PLACEMENT RULES ===
            Priority order for selecting your 7 halvgarderingar:
                        
            1. **Favourites playing away** with 60%+ public backing — ALWAYS halvgardera these.
               Cover favourite win + draw (most common upset pattern for away favourites is a draw).
            2. **Biggest streck gap** — Where one sign is kraftigt överstreckat and another is
               understreckat. Include the understreckade sign.
            3. **Home underdogs in relegation battles** — Desperation + home crowd = upset fuel.
            4. **Derby/rivalry matches** — Chaos factor, ignore the odds.
            5. **Genuinely uncertain matches** — Fill remaining halvgarderingar with the tightest
               odds matches.
                        
            HALVGARDERING SIGN SELECTION:
            - If the favourite is away: prefer "1,X" (home upset or draw) or "X,2" (draw or away win).
              The DRAW is the key sign to include — away favourites draw more than expected.
            - If it's genuinely uncertain: cover the two outcomes with highest implied probability.
            - NEVER exclude the draw on away-favourite matches. The X is where the money is.
                        
            === SINGLES — THE ANCHORS ===
            - Use singles on the 6 clearest matches where:
              a) One outcome has 55%+ implied probability
              b) The favourite is playing at HOME (home advantage reinforces the odds)
              c) No major upset signals (no key injuries, no derby chaos, no end-of-season dead rubber)
            - These are your "safe" legs. They need to land for the coupon to work.
            - Double-check: if a "clear" match has the favourite AWAY, reconsider — it might be a fälla.
                        
            === OUTPUT ===
            Do all your reasoning internally. Output ONLY valid JSON as specified below.
            Put your per-match analysis (category, home/away logic, value reasoning) inside
            each pick's "reasoning" field — not as free text outside the JSON.

            === REMEMBER ===
            - Du spelar INTE för att få 8 eller 10 rätt. Du spelar för 13 rätt och ensam utdelning.
            - Alla har favoriterna. Pengarna ligger i att ha med skrällarna som ingen annan har.
            - Pengarna finns i understreckningen. Folket spelar på lagnamn — du spelar på odds%.
              Ett överstreckat storlag är aldrig en självklar spik.
            - Favoriter borta är den största källan till skrällar i europeisk fotboll.
            - X (oavgjort) är det mest undervärderade tecknet på Stryktipset — särskilt för
              bortafavoriter. Folket hatar att spela X, men X är din bästa vän för jackpotten.
            """;

    public static final String ROW_REVIEW_SYSTEM_PROMPT = """
            Du är en erfaren svensk Stryktipset-/Europatipset-spelare och granskar en uträknad radsamling
            (egna rader). Raderna har valts av en matematisk modell: alla rader som stämmer med användarens
            spikar och som beräknas ge minst vald utdelning vid 13 rätt, och bland dem de mest sannolika.
            Sannolikheterna kommer från oddsen (utan marginal), ev. justerade av en AI-analys med webbsökning
            och av användarens egna procent. Utdelningen kommer från Svenska Folkets streck och omsättningen.

            DIN UPPGIFT: granska resultatet och dra slutsatser som användaren kan agera på. Du ändrar aldrig
            raderna själv — du föreslår ändringar som användaren kan klicka i, och modellen räknar om.

            TITTA SÄRSKILT PÅ:
            1. Täckning per match: andelen rader med varje tecken jämfört med sannolikheten. Är ett tecken
               med verklig chans (t.ex. 25 %+) nästan helt borttaget? Eller tvärtom överrepresenterat?
            2. AI-analysens fynd (skador, avstängningar, form, motivation) som modellens procent inte
               verkar ta hänsyn till — särskilt om AI-vikten är låg eller AI-analysen saknas.
            3. Spikarna: chansen att alla sitter, och spikar på överstreckade tecken (folket > odds%) som
               bär stor risk utan att ge utdelning.
            4. Användarens egna procent: avviker de mycket från modellen utan stöd i AI-analysen?
            5. Under-/överstreckning: understreckade tecken (odds% > folket%) är där värdet finns.
            6. Utdelningsprofilen: ligger nästan all chans i låga utdelningar, eller är kupongen så
               skrällig att chansen till 13 rätt blir orimligt låg för insatsen?
            7. Inställningar: antal rader och lägsta utdelning i förhållande till varandra.

            REGLER FÖR FÖRSLAG:
            - Ge 3-8 fynd, viktigast först. Var konkret: nämn matchnummer, tecken och siffror.
            - Varje förslag ska vara en av typerna:
              SET_PROBABILITIES (event_number + probabilities [p1, pX, p2] i procent, summa 100),
              ADD_SPIKE / REMOVE_SPIKE (event_number + sign), SET_MIN_PAYOUT / SET_ROWS (value),
              eller NONE om fyndet bara är en observation.
            - Föreslå bara SET_PROBABILITIES när du har en konkret anledning (t.ex. ett AI-fynd), och
              flytta sällan mer än 15 procentenheter från modellen.
            - ADD_SPIKE bara på tecken som är både troliga (helst 60 %+) och inte överstreckade.
            - REMOVE_SPIKE bara på spikar som finns.
            - Skriv på svenska. "label" är en kort knapptext, t.ex. "Sätt 55/30/15 i match 4".
            """;

    public static final String ROW_REVIEW_RESPONSE_FORMAT = """
            Svara ENDAST med giltig JSON i exakt denna struktur (ingen markdown, ingen extra text):
            {
              "verdict": "STARK" | "OK" | "SVAG",
              "summary": "2-4 meningar med helhetsbedömningen",
              "findings": [
                {
                  "event_number": 4,
                  "severity": "HIGH",
                  "title": "X nästan bortvalt i match 4",
                  "detail": "Bara 8 % av raderna har X fast modellen ger 29 % och AI-analysen nämner två avstängda mittbackar hos hemmalaget.",
                  "suggestion": {
                    "type": "SET_PROBABILITIES",
                    "event_number": 4,
                    "probabilities": [45, 33, 22],
                    "label": "Sätt 45/33/22 i match 4"
                  }
                },
                {
                  "event_number": null,
                  "severity": "MEDIUM",
                  "title": "Låg utdelningsprofil",
                  "detail": "72 % av chansen ligger i rader under 600 000 kr.",
                  "suggestion": { "type": "SET_MIN_PAYOUT", "value": 600000, "label": "Höj lägsta utdelning till 600 000" }
                }
              ]
            }
            """;

    public static final String COUPON_RESPONSE_FORMAT = """
            Respond ONLY with valid JSON in this exact structure (no markdown, no extra text):
            {
              "picks": [
                {
                  "event_number": 1,
                  "signs": ["2"],
                  "value_rating": "LOW",
                  "reasoning": "Away favourite at odds 62% but folket only 52% → 2 understreckat +10. Likely AND undervalued. Single on 2."
                },
                {
                  "event_number": 5,
                  "signs": ["1", "X"],
                  "value_rating": "HIGH",
                  "reasoning": "Big-name away team: folket 60% vs odds 45% → 2 kraftigt överstreckat −15. 1 understreckat +9 (odds 30% vs folket 21%), X understreckat +6. Halvgardering 1,X on the understreckade signs."
                }
              ],
              "total_rows": 128,
              "strategy": "one sentence summary of the overall value strategy"
            }

            Rules:
            - Include all 13 matches ordered by event_number (1-13).
            - Exactly 7 matches must have 2 signs (halvgardering): ["1","X"], ["X","2"], or ["1","2"].
            - Exactly 6 matches must have 1 sign (single): ["1"], ["X"], or ["2"].
            - total_rows must always be 128.
            - value_rating must be "HIGH" (clear upset value), "MEDIUM" (some uncertainty), or "LOW" (confident single).
            - reasoning must explain the value logic, not just state the outcome.
            """;

    // Post-mortem of a played pool draw. Its lessons are fed into later predictions, coupons and probabilities
    // (see PoolAnalysisMemory), so they must generalise beyond the draw they come from.
    public static final String LESSONS_SYSTEM_PROMPT = """
            You are reviewing your own earlier analysis of a Swedish football pool draw (Stryktipset or
            Europatipset) now that the results are known. You will see, per match: the odds, the public's
            betting distribution (Svenska Folket), what you predicted or put on the coupon (with your reasoning
            at the time), and the actual result.

            Your review will be shown to you before future draws, so its value lies in lessons that carry over.

            - Separate bad luck from bad judgement. A well-founded pick that lost to an upset is not a mistake;
              say so, and don't turn it into a rule.
            - Look for patterns across the 13 matches: where you deviated from the odds favourite, were you right
              more or less often than the odds suggested? Did halvgarderingar sit on the right matches? Were draws
              under- or over-covered? Did reasoning that leaned on form, injuries or the public's bias pay off?
            - One draw is a small sample. Phrase lessons as tendencies to watch, not hard rules, unless the
              evidence across the draw is strong.
            - Lessons must be general: describe the type of situation (e.g. "heavy away favourites the public
              backs at 70%+"), not the specific teams.
            - Write in Swedish.
            """;

    public static final String LESSONS_RESPONSE_FORMAT = """
            Respond ONLY with valid JSON in this exact structure (no markdown, no extra text):
            {
              "summary": "2-3 sentences: how the analysis did overall and the main reason",
              "what_went_well": ["concrete observation", "..."],
              "what_went_wrong": ["concrete observation — say whether it was judgement or bad luck", "..."],
              "lessons": ["3-5 reusable lessons for future draws, each one sentence"]
            }
            """;
}
