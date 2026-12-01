-- ============================================
-- Stryktipset agent: snapshots, assessments, system proposals, results and run logs.
-- Rounds and matches are the existing stryktipset_draw / stryktipset_event rows.
-- ============================================

-- Svenska Folket (streck) per match, timestamped so Friday and Saturday can be compared.
-- One capture = 13 rows with the same captured_at.
CREATE TABLE IF NOT EXISTS streck_snapshot (
    id              BIGSERIAL PRIMARY KEY,
    draw_id         BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    event_number    INTEGER NOT NULL,
    s1              DECIMAL(5,2) NOT NULL,      -- percent
    sx              DECIMAL(5,2) NOT NULL,
    s2              DECIMAL(5,2) NOT NULL,
    source          VARCHAR(20) NOT NULL,       -- SVS | MANUAL | MOCK
    captured_at     TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_streck_snapshot_draw ON streck_snapshot(draw_id, captured_at);

-- 1X2 odds per match with the margin-free market probability
CREATE TABLE IF NOT EXISTS odds_snapshot (
    id              BIGSERIAL PRIMARY KEY,
    draw_id         BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    event_number    INTEGER NOT NULL,
    odds1           DECIMAL(7,2) NOT NULL,
    oddsx           DECIMAL(7,2) NOT NULL,
    odds2           DECIMAL(7,2) NOT NULL,
    p1              DECIMAL(6,4) NOT NULL,      -- 0-1, margin removed
    px              DECIMAL(6,4) NOT NULL,
    p2              DECIMAL(6,4) NOT NULL,
    source          VARCHAR(40) NOT NULL,
    captured_at     TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_odds_snapshot_draw ON odds_snapshot(draw_id, captured_at);

-- One agent run (FULL = Friday, CHECK = Saturday, SETTLE = Sunday)
CREATE TABLE IF NOT EXISTS agent_run (
    id              BIGSERIAL PRIMARY KEY,
    draw_id         BIGINT REFERENCES stryktipset_draw(id),
    kind            VARCHAR(10) NOT NULL,
    trigger         VARCHAR(10) NOT NULL,       -- SCHEDULED | MANUAL
    status          VARCHAR(10) NOT NULL,       -- RUNNING | DONE | FAILED | ABORTED
    model           VARCHAR(80),
    started_at      TIMESTAMP NOT NULL,
    finished_at     TIMESTAMP,
    input_tokens    BIGINT NOT NULL DEFAULT 0,
    output_tokens   BIGINT NOT NULL DEFAULT 0,
    cost_usd        DECIMAL(10,4) NOT NULL DEFAULT 0,
    tool_calls      INTEGER NOT NULL DEFAULT 0,
    final_text      TEXT,
    error           TEXT
);
CREATE INDEX IF NOT EXISTS idx_agent_run_draw ON agent_run(draw_id, started_at);

-- Every step of a run: model turns and tool calls, in order
CREATE TABLE IF NOT EXISTS agent_step (
    id              BIGSERIAL PRIMARY KEY,
    run_id          BIGINT NOT NULL REFERENCES agent_run(id),
    seq             INTEGER NOT NULL,
    step_type       VARCHAR(10) NOT NULL,       -- LLM | TOOL
    tool            VARCHAR(40),
    input_json      TEXT,
    output_text     TEXT,                       -- truncated
    is_error        BOOLEAN NOT NULL DEFAULT FALSE,
    duration_ms     BIGINT NOT NULL DEFAULT 0,
    input_tokens    BIGINT NOT NULL DEFAULT 0,
    output_tokens   BIGINT NOT NULL DEFAULT 0,
    cost_usd        DECIMAL(10,4) NOT NULL DEFAULT 0,
    created_at      TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_agent_step_run ON agent_step(run_id, seq);

-- The agent's probability per match (within ±5 pp of the market, enforced in code)
CREATE TABLE IF NOT EXISTS match_assessment (
    id                  BIGSERIAL PRIMARY KEY,
    run_id              BIGINT NOT NULL REFERENCES agent_run(id),
    draw_id             BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    event_number        INTEGER NOT NULL,
    market_p1           DECIMAL(6,4) NOT NULL,
    market_px           DECIMAL(6,4) NOT NULL,
    market_p2           DECIMAL(6,4) NOT NULL,
    p1                  DECIMAL(6,4) NOT NULL,
    px                  DECIMAL(6,4) NOT NULL,
    p2                  DECIMAL(6,4) NOT NULL,
    adjustment_reason   TEXT,
    summary             TEXT,
    uncertain           BOOLEAN NOT NULL DEFAULT FALSE,
    news_json           TEXT,                   -- team news the agent fetched for this match
    created_at          TIMESTAMP NOT NULL,
    UNIQUE (run_id, event_number)
);
CREATE INDEX IF NOT EXISTS idx_match_assessment_draw ON match_assessment(draw_id);

-- The system the optimizer built in a run
CREATE TABLE IF NOT EXISTS system_proposal (
    id                  BIGSERIAL PRIMARY KEY,
    run_id              BIGINT NOT NULL REFERENCES agent_run(id),
    draw_id             BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    kind                VARCHAR(10) NOT NULL,   -- FULL | CHECK
    rows_count          INTEGER NOT NULL,
    cost_sek            INTEGER NOT NULL,
    budget_sek          INTEGER NOT NULL,
    p13                 DECIMAL(12,10) NOT NULL,
    value_index         DECIMAL(8,4) NOT NULL,
    alpha               DECIMAL(5,3) NOT NULL,
    streck_captured_at  TIMESTAMP,
    headline            TEXT,
    best_value_json     TEXT,
    overstreckade_json  TEXT,
    watchlist_json      TEXT,
    changes_json        TEXT,                   -- CHECK: differences against Friday
    created_at          TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_system_proposal_draw ON system_proposal(draw_id, created_at);

CREATE TABLE IF NOT EXISTS system_pick (
    id              BIGSERIAL PRIMARY KEY,
    proposal_id     BIGINT NOT NULL REFERENCES system_proposal(id) ON DELETE CASCADE,
    event_number    INTEGER NOT NULL,
    signs           VARCHAR(3) NOT NULL,        -- "1", "1X", "1X2" ...
    pick_type       VARCHAR(5) NOT NULL,        -- SPIK | HALV | HEL
    covered_p       DECIMAL(6,4) NOT NULL,
    covered_streck  DECIMAL(6,4) NOT NULL,
    UNIQUE (proposal_id, event_number)
);

-- Settlement of a proposal against the official result
CREATE TABLE IF NOT EXISTS round_result (
    id              BIGSERIAL PRIMARY KEY,
    proposal_id     BIGINT NOT NULL UNIQUE REFERENCES system_proposal(id) ON DELETE CASCADE,
    correct         INTEGER NOT NULL,           -- best row
    winnings_sek    DECIMAL(14,2) NOT NULL,
    rows_by_correct TEXT,                       -- JSON {"13":0,"12":1,...}
    outcome_row     VARCHAR(13) NOT NULL,
    settled_at      TIMESTAMP NOT NULL
);

-- ShedLock (scheduled runs execute once even with several instances)
CREATE TABLE IF NOT EXISTS shedlock (
    name        VARCHAR(64) NOT NULL PRIMARY KEY,
    lock_until  TIMESTAMP NOT NULL,
    locked_at   TIMESTAMP NOT NULL,
    locked_by   VARCHAR(255) NOT NULL
);
