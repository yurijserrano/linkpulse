CREATE TABLE links (
    code varchar(8) COLLATE "C" PRIMARY KEY,
    destination_url varchar(2048) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT links_code_format CHECK (code ~ '^[A-Za-z0-9]{8}$'),
    CONSTRAINT links_destination_nonempty CHECK (length(destination_url) > 0)
);
