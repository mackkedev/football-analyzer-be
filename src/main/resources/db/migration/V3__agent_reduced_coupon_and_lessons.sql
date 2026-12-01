-- ============================================
-- Stryktipset agent v2: a reduced coupon of single rows aimed at high payouts, the agent's own post-mortem
-- after every round (fed into the next analysis), and the rows the user actually played.
-- ============================================

-- The coupon's parameters and estimates (value_index now = expected 13-rätt return per krona)
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS strategy VARCHAR(10);          -- VALUE | SOLO
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS payout_floor BIGINT;           -- min estimated 13-rätt payout per row
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS spikes VARCHAR(40);            -- e.g. "3:1, 9:X"
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS excluded VARCHAR(80);          -- e.g. "1:2, 6:1X"
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS coupon_reason TEXT;            -- the agent's reasoning for the frame
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS expected_return DECIMAL(16,2); -- Σ p × estimated payout (13 rätt)
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS solo_p13 DECIMAL(12,10);       -- chance of 13 rätt alone
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS min_payout BIGINT;
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS max_payout BIGINT;
ALTER TABLE system_proposal ADD COLUMN IF NOT EXISTS net_sale_used BIGINT;

-- Per match: how many coupon rows carry each sign
ALTER TABLE system_pick ADD COLUMN IF NOT EXISTS rows_1 INTEGER NOT NULL DEFAULT 0;
ALTER TABLE system_pick ADD COLUMN IF NOT EXISTS rows_x INTEGER NOT NULL DEFAULT 0;
ALTER TABLE system_pick ADD COLUMN IF NOT EXISTS rows_2 INTEGER NOT NULL DEFAULT 0;

-- The single rows of the agent's coupon
CREATE TABLE IF NOT EXISTS coupon_row (
    id              BIGSERIAL PRIMARY KEY,
    proposal_id     BIGINT NOT NULL REFERENCES system_proposal(id) ON DELETE CASCADE,
    seq             INTEGER NOT NULL,
    signs           VARCHAR(13) NOT NULL,       -- "1X21..." one sign per match
    probability     DECIMAL(14,12) NOT NULL,
    est_payout      BIGINT NOT NULL,
    alone_chance    DECIMAL(6,4) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_coupon_row_proposal ON coupon_row(proposal_id, seq);

-- The agent's post-mortem of a settled round, read before the next analysis
CREATE TABLE IF NOT EXISTS agent_lesson (
    id                  BIGSERIAL PRIMARY KEY,
    draw_id             BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    proposal_id         BIGINT REFERENCES system_proposal(id) ON DELETE SET NULL,
    run_id              BIGINT REFERENCES agent_run(id),
    model               VARCHAR(80),
    summary             TEXT,
    public_mistakes     TEXT,                   -- JSON list: where Svenska folket was wrong
    own_mistakes        TEXT,                   -- JSON list: where the agent was wrong
    lessons             TEXT,                   -- JSON list: rules to keep in mind next time
    facts               TEXT,                   -- JSON: the numbers the post-mortem rests on (computed in code)
    created_at          TIMESTAMP NOT NULL,
    UNIQUE (draw_id)
);

-- Rows the user actually submitted to Svenska Spel (may differ from the agent's coupon)
CREATE TABLE IF NOT EXISTS played_coupon (
    id              BIGSERIAL PRIMARY KEY,
    draw_id         BIGINT NOT NULL REFERENCES stryktipset_draw(id),
    file_name       VARCHAR(200),
    rows_text       TEXT NOT NULL,              -- one row per line, "1X21..."
    rows_count      INTEGER NOT NULL,
    uploaded_at     TIMESTAMP NOT NULL,
    correct         INTEGER,
    winnings_sek    DECIMAL(14,2),
    rows_by_correct TEXT,
    settled_at      TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_played_coupon_draw ON played_coupon(draw_id);
