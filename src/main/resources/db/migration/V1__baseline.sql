-- Baseline: the schema as it was managed by schema.sql/data.sql before Flyway.
-- Existing databases are baselined at version 1 and skip this file (spring.flyway.baseline-on-migrate).

-- ============================================
-- LEAGUES
-- ============================================
CREATE TABLE IF NOT EXISTS league (
    id              BIGSERIAL PRIMARY KEY,
    name            VARCHAR(100) NOT NULL,
    country         VARCHAR(50) NOT NULL,
    api_league_id   INTEGER NOT NULL UNIQUE,
    current_season  INTEGER NOT NULL,
    logo_url        VARCHAR(500),
    api_competition_code VARCHAR(5),
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

-- ============================================
-- TEAMS
-- ============================================
CREATE TABLE IF NOT EXISTS team (
    id              BIGSERIAL PRIMARY KEY,
    name            VARCHAR(100) NOT NULL,
    short_name      VARCHAR(10),
    logo_url        VARCHAR(500),
    api_team_id     INTEGER NOT NULL UNIQUE,
    league_id       BIGINT NOT NULL REFERENCES league(id),
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_team_league ON team(league_id);
CREATE INDEX IF NOT EXISTS idx_team_api_id ON team(api_team_id);

-- ============================================
-- GAMEWEEKS
-- ============================================
CREATE TABLE IF NOT EXISTS gameweek (
    id              BIGSERIAL PRIMARY KEY,
    league_id       BIGINT NOT NULL REFERENCES league(id),
    round_number    INTEGER NOT NULL,
    label           VARCHAR(100),
    start_date      DATE,
    end_date        DATE,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE(league_id, round_number)
);

CREATE INDEX IF NOT EXISTS idx_gameweek_league ON gameweek(league_id);

-- ============================================
-- MATCHES
-- ============================================
CREATE TABLE IF NOT EXISTS match (
    id              BIGSERIAL PRIMARY KEY,
    league_id       BIGINT NOT NULL REFERENCES league(id),
    gameweek_id     BIGINT REFERENCES gameweek(id),
    home_team_id    BIGINT NOT NULL REFERENCES team(id),
    away_team_id    BIGINT NOT NULL REFERENCES team(id),
    api_fixture_id  INTEGER NOT NULL UNIQUE,
    kickoff_time    TIMESTAMP NOT NULL,
    status          VARCHAR(20) NOT NULL DEFAULT 'SCHEDULED',
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_match_league ON match(league_id);
CREATE INDEX IF NOT EXISTS idx_match_gameweek ON match(gameweek_id);
CREATE INDEX IF NOT EXISTS idx_match_kickoff ON match(kickoff_time);
CREATE INDEX IF NOT EXISTS idx_match_status ON match(status);
CREATE INDEX IF NOT EXISTS idx_match_home_team ON match(home_team_id);
CREATE INDEX IF NOT EXISTS idx_match_away_team ON match(away_team_id);

-- ============================================
-- MATCH ODDS (The Odds API, median across bookmakers)
-- ============================================
CREATE TABLE IF NOT EXISTS match_odds (
    id                  BIGSERIAL PRIMARY KEY,
    match_id            BIGINT NOT NULL UNIQUE REFERENCES match(id) ON DELETE CASCADE,
    provider_event_id   VARCHAR(64),
    home_win            DECIMAL(7,3),
    draw                DECIMAL(7,3),
    away_win            DECIMAL(7,3),
    over_25             DECIMAL(7,3),
    under_25            DECIMAL(7,3),
    btts_yes            DECIMAL(7,3),
    btts_no             DECIMAL(7,3),
    bookmakers          INTEGER,
    updated_at          TIMESTAMP NOT NULL DEFAULT NOW()
);

-- ============================================
-- MATCH RESULTS
-- ============================================
CREATE TABLE IF NOT EXISTS match_result (
    id                      BIGSERIAL PRIMARY KEY,
    match_id                BIGINT NOT NULL UNIQUE REFERENCES match(id),
    home_goals_1st_half     INTEGER,
    away_goals_1st_half     INTEGER,
    home_goals_2nd_half     INTEGER,
    away_goals_2nd_half     INTEGER,
    home_goals_total        INTEGER NOT NULL,
    away_goals_total        INTEGER NOT NULL,
    home_corners            INTEGER,
    away_corners            INTEGER,
    home_yellow_cards       INTEGER,
    away_yellow_cards       INTEGER,
    home_red_cards          INTEGER,
    away_red_cards          INTEGER,
    full_time_result        VARCHAR(1) NOT NULL, -- '1', 'X', '2'
    btts                    BOOLEAN NOT NULL,
    more_goals_2nd_half     BOOLEAN,
    goals_total             DECIMAL(4,1) NOT NULL,
    updated_at              TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_match_result_match ON match_result(match_id);

-- ============================================
-- TEAM FORM (rolling stats)
-- ============================================
CREATE TABLE IF NOT EXISTS team_form (
    id                          BIGSERIAL PRIMARY KEY,
    team_id                     BIGINT NOT NULL REFERENCES team(id),
    league_id                   BIGINT NOT NULL REFERENCES league(id),
    season                      INTEGER NOT NULL,
    matches_played              INTEGER NOT NULL DEFAULT 0,
    wins                        INTEGER NOT NULL DEFAULT 0,
    draws                       INTEGER NOT NULL DEFAULT 0,
    losses                      INTEGER NOT NULL DEFAULT 0,
    goals_scored                INTEGER NOT NULL DEFAULT 0,
    goals_conceded              INTEGER NOT NULL DEFAULT 0,
    avg_goals_scored            DECIMAL(4,2) DEFAULT 0,
    avg_goals_conceded          DECIMAL(4,2) DEFAULT 0,
    avg_corners_for             DECIMAL(4,2) DEFAULT 0,
    avg_corners_against         DECIMAL(4,2) DEFAULT 0,
    avg_yellow_cards            DECIMAL(4,2) DEFAULT 0,
    avg_red_cards               DECIMAL(4,2) DEFAULT 0,
    btts_percentage             DECIMAL(5,2) DEFAULT 0,
    over_25_percentage          DECIMAL(5,2) DEFAULT 0,
    more_goals_2nd_half_pct     DECIMAL(5,2) DEFAULT 0,
    home_wins                   INTEGER DEFAULT 0,
    home_draws                  INTEGER DEFAULT 0,
    home_losses                 INTEGER DEFAULT 0,
    away_wins                   INTEGER DEFAULT 0,
    away_draws                  INTEGER DEFAULT 0,
    away_losses                 INTEGER DEFAULT 0,
    last_5_form                 VARCHAR(5),
    league_position             INTEGER,
    updated_at                  TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE(team_id, league_id, season)
);

CREATE INDEX IF NOT EXISTS idx_team_form_team ON team_form(team_id);
CREATE INDEX IF NOT EXISTS idx_team_form_league_season ON team_form(league_id, season);

-- ============================================
-- ANALYSIS (AI predictions)
-- ============================================
CREATE TABLE IF NOT EXISTS analysis (
    id                              BIGSERIAL PRIMARY KEY,
    match_id                        BIGINT NOT NULL UNIQUE REFERENCES match(id),
    result_prediction               VARCHAR(3) NOT NULL,    -- '1', 'X', '2', '1,X', 'X,2', '1,2'
    result_confidence               DECIMAL(3,2) NOT NULL,
    btts_prediction                 BOOLEAN NOT NULL,
    btts_confidence                 DECIMAL(3,2) NOT NULL,
    more_goals_2nd_half_prediction  BOOLEAN NOT NULL,
    more_goals_2nd_half_confidence  DECIMAL(3,2) NOT NULL,
    most_shots_on_goal              VARCHAR(4),             -- 'HOME' or 'AWAY'
    most_yellow_cards               VARCHAR(4),             -- 'HOME' or 'AWAY'
    most_corners                    VARCHAR(4),             -- 'HOME' or 'AWAY'
    reasoning                       TEXT,
    raw_ai_response                 TEXT,
    model_used                      VARCHAR(50),
    analyzed_at                     TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_analysis_match ON analysis(match_id);

-- ============================================
-- PREDICTION ACCURACY
-- ============================================
CREATE TABLE IF NOT EXISTS prediction_accuracy (
    id                          BIGSERIAL PRIMARY KEY,
    analysis_id                 BIGINT NOT NULL UNIQUE REFERENCES analysis(id),
    match_id                    BIGINT NOT NULL REFERENCES match(id),
    result_correct              BOOLEAN,
    btts_correct                BOOLEAN,
    more_goals_2nd_half_correct BOOLEAN,
    shots_correct               BOOLEAN,    -- null if shots data unavailable
    yellow_cards_correct        BOOLEAN,
    corners_correct             BOOLEAN,
    score                       INTEGER,    -- points out of 5 (shots excluded when null)
    evaluated_at                TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_accuracy_match ON prediction_accuracy(match_id);
CREATE INDEX IF NOT EXISTS idx_accuracy_analysis ON prediction_accuracy(analysis_id);

-- ============================================
-- STRYKTIPSET DRAWS
-- ============================================
CREATE TABLE IF NOT EXISTS stryktipset_draw (
    id              BIGSERIAL PRIMARY KEY,
    draw_number     INTEGER NOT NULL UNIQUE,
    draw_state      VARCHAR(20) NOT NULL,
    reg_close_time  TIMESTAMP NOT NULL,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_stryktipset_draw_number ON stryktipset_draw(draw_number);
CREATE INDEX IF NOT EXISTS idx_stryktipset_draw_state ON stryktipset_draw(draw_state);

-- ============================================
-- STRYKTIPSET EVENTS (13 matches per draw)
-- ============================================
CREATE TABLE IF NOT EXISTS stryktipset_event (
    id              BIGSERIAL PRIMARY KEY,
    draw_id         BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    event_number    INTEGER NOT NULL,
    home_team       VARCHAR(100) NOT NULL,
    away_team       VARCHAR(100) NOT NULL,
    league_name     VARCHAR(100),
    kickoff_time    TIMESTAMP,
    odds_1          DECIMAL(6,2),
    odds_x          DECIMAL(6,2),
    odds_2          DECIMAL(6,2),
    sf_1            DECIMAL(5,2),
    sf_x            DECIMAL(5,2),
    sf_2            DECIMAL(5,2),
    ai_prediction   VARCHAR(1),         -- '1', 'X', '2'
    ai_confidence   DECIMAL(3,2),
    ai_reasoning    TEXT,
    actual_result   VARCHAR(1),         -- '1', 'X', '2'
    home_goals      INTEGER,
    away_goals      INTEGER,
    coupon_signs    VARCHAR(5),
    coupon_reasoning TEXT,
    UNIQUE(draw_id, event_number)
);

CREATE INDEX IF NOT EXISTS idx_stryktipset_event_draw ON stryktipset_event(draw_id);

-- ============================================
-- MIGRATION: support multiple Svenska Spel products (stryktipset, europatipset)
-- ============================================
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS product VARCHAR(20) NOT NULL DEFAULT 'stryktipset';
ALTER TABLE stryktipset_draw DROP CONSTRAINT IF EXISTS stryktipset_draw_draw_number_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_stryktipset_draw_product_number ON stryktipset_draw(product, draw_number);

-- ============================================
-- MIGRATION: turnover, opening odds and payouts (row value / backtest)
-- ============================================
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS net_sale DECIMAL(14,2);
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS start_odds_1 DECIMAL(6,2);
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS start_odds_x DECIMAL(6,2);
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS start_odds_2 DECIMAL(6,2);

-- Actual payout per prize tier (13/12/11/10 rätt) once a draw is finalized
CREATE TABLE IF NOT EXISTS stryktipset_payout (
    id          BIGSERIAL PRIMARY KEY,
    draw_id     BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    win_div     INTEGER NOT NULL,          -- 0 = 13 rätt, 1 = 12 rätt, 2 = 11 rätt, 3 = 10 rätt
    name        VARCHAR(20) NOT NULL,
    winners     INTEGER NOT NULL,
    amount      DECIMAL(14,2) NOT NULL,    -- payout per winning row (SEK)
    UNIQUE(draw_id, win_div)
);

CREATE INDEX IF NOT EXISTS idx_stryktipset_payout_draw ON stryktipset_payout(draw_id);

-- ============================================
-- MIGRATION: AI probability estimates (web-researched) per pool match
-- ============================================
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_prob_1 DECIMAL(5,4);
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_prob_x DECIMAL(5,4);
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_prob_2 DECIMAL(5,4);
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_prob_reasoning TEXT;
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_prob_factors TEXT;
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_prob_sources TEXT;
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_prob_updated_at TIMESTAMP;

-- ============================================
-- MIGRATION: AI analysis memory — every AI run on a pool draw, evaluated against the result,
-- plus the AI's own post-mortem, fed back into later analyses
-- ============================================
CREATE TABLE IF NOT EXISTS ai_pool_analysis (
    id              BIGSERIAL PRIMARY KEY,
    draw_id         BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    kind            VARCHAR(20) NOT NULL,      -- PREDICTIONS | COUPON | PROBABILITIES
    model           VARCHAR(80),               -- which AI answered (Gemini or the Claude fallback)
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    summary         TEXT,                      -- e.g. the coupon strategy
    picks           TEXT NOT NULL,             -- JSON: per match odds, public %, the AI's sign(s)/probabilities, reasoning
    evaluated_at    TIMESTAMP,
    hits            INTEGER,                   -- matches where the AI's sign(s) contained the result
    total           INTEGER,
    ai_avg_prob     DECIMAL(6,4),              -- PROBABILITIES: average probability the AI gave the actual outcome
    odds_avg_prob   DECIMAL(6,4)               -- ... and what the odds gave it
);

CREATE INDEX IF NOT EXISTS idx_ai_pool_analysis_draw ON ai_pool_analysis(draw_id, kind);
CREATE INDEX IF NOT EXISTS idx_ai_pool_analysis_unevaluated ON ai_pool_analysis(evaluated_at) WHERE evaluated_at IS NULL;

-- The AI's post-mortem of a played draw (JSON: summary, what went well/wrong, lessons)
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_lessons TEXT;
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_lessons_at TIMESTAMP;

-- ============================================
-- MIGRATION: big-win value picks from the AI probability analysis, and who answered
-- ============================================
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_value_signs VARCHAR(5);   -- e.g. "X" or "X,2"; '' = none
ALTER TABLE stryktipset_event ADD COLUMN IF NOT EXISTS ai_value_note TEXT;
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_big_win_plan TEXT;
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_prob_model VARCHAR(80);
ALTER TABLE stryktipset_draw ADD COLUMN IF NOT EXISTS ai_prob_searches INTEGER;

-- Leagues (was data.sql)
INSERT INTO league (name, country, api_league_id, current_season, api_competition_code) VALUES
    ('Premier League', 'England', 39, 2026, 'PL'),
    ('Serie A', 'Italy', 135, 2026, 'SA'),
    ('Bundesliga', 'Germany', 78, 2026, 'BL1'),
    ('La Liga', 'Spain', 140, 2026, 'PD'),
    ('Championship', 'England', 40, 2026, 'ELC')
ON CONFLICT (api_league_id) DO UPDATE SET
    current_season = EXCLUDED.current_season,
    api_competition_code = EXCLUDED.api_competition_code;
