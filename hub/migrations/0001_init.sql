-- TokenCast Hub schema

CREATE TABLE subscribers (
  email           TEXT PRIMARY KEY,          -- lowercased, trimmed
  created_at      TEXT NOT NULL,             -- ISO 8601 UTC
  app_version     TEXT,
  locale          TEXT,
  country         TEXT,                      -- two-letter code from Cloudflare
  source          TEXT,
  unsub_token     TEXT NOT NULL UNIQUE,
  unsubscribed_at TEXT
);
CREATE INDEX subscribers_created_at ON subscribers(created_at);

-- key/value app settings served by GET /v1/config
CREATE TABLE settings (
  key   TEXT PRIMARY KEY,
  value TEXT NOT NULL
);
INSERT INTO settings (key, value) VALUES
  ('announcement', ''),
  ('latest_version', ''),
  ('min_version', ''),
  ('flags', '{}');

-- anonymous app opens per UTC day; no ids, no IPs
CREATE TABLE opens (
  day   TEXT PRIMARY KEY,                    -- YYYY-MM-DD
  count INTEGER NOT NULL DEFAULT 0
);

-- rate limits and login lockouts; bucket = purpose + keyed hash of IP + time window
CREATE TABLE rate_limits (
  bucket     TEXT PRIMARY KEY,
  count      INTEGER NOT NULL,
  expires_at INTEGER NOT NULL               -- unix seconds
);
CREATE INDEX rate_limits_expires_at ON rate_limits(expires_at);
