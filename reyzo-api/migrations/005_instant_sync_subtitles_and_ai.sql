-- REYZO v3.4.0 Migration (005_instant_sync_subtitles_and_ai.sql)
-- 1. Adds custom_subtitles_json to vod_overrides (Movie Sources & Subtitles in Admin Panel)
-- 2. Seeds catalog_version for zero-delay Instant Sync between Admin Panel and Android app
-- 3. Seeds REYZO AI remote settings (ai_enabled, ai_daily_limit)
-- 4. Adds Zero-KV D1 tables for REYZO AI daily per-user quotas and common query cache

ALTER TABLE vod_overrides ADD COLUMN custom_subtitles_json TEXT NOT NULL DEFAULT '[]';

INSERT OR IGNORE INTO app_config (key, value, updated_at, updated_by) VALUES
  ('catalog_version', '1', 0, 'system'),
  ('ai_enabled', 'true', 0, 'system'),
  ('ai_daily_limit', '20', 0, 'system');

CREATE TABLE IF NOT EXISTS ai_usage_daily (
  user_key TEXT NOT NULL,
  day_key TEXT NOT NULL,
  count INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (user_key, day_key)
);

CREATE INDEX IF NOT EXISTS idx_ai_usage_day ON ai_usage_daily(day_key);

CREATE TABLE IF NOT EXISTS ai_response_cache (
  cache_key TEXT PRIMARY KEY,
  response_json TEXT NOT NULL,
  lang TEXT NOT NULL DEFAULT 'ar',
  created_at INTEGER NOT NULL DEFAULT 0,
  expires_at INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_ai_cache_expires ON ai_response_cache(expires_at);
