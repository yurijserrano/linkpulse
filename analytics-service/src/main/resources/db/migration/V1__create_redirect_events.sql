CREATE TABLE redirect_events (
    event_id uuid PRIMARY KEY,
    code varchar(8) COLLATE "C" NOT NULL,
    occurred_at timestamptz NOT NULL,
    CONSTRAINT redirect_events_code_format CHECK (code ~ '^[A-Za-z0-9]{8}$')
);

CREATE INDEX redirect_events_code_occurred_at_idx ON redirect_events (code, occurred_at);
