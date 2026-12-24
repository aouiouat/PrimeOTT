-- REYZO v3.0.0 Migration 004: Official Telegram Channel, Support URL & Standalone Xtream Config in D1

INSERT OR IGNORE INTO app_config (key, value, updated_at, updated_by) VALUES
  ('telegram_channel_url', 'https://t.me/reyzo_official', 0, 'migration_004'),
  ('support_url', 'https://t.me/REYZO_Support', 0, 'migration_004'),
  ('xtream_host', 'http://kwick.cc:8080', 0, 'migration_004'),
  ('xtream_username', 'Harry123', 0, 'migration_004'),
  ('xtream_password', 'Alicea', 0, 'migration_004');

UPDATE app_config SET value = 'http://kwick.cc:8080' WHERE key = 'xtream_host' AND (value IS NULL OR TRIM(value) = '');
UPDATE app_config SET value = 'Harry123' WHERE key = 'xtream_username' AND (value IS NULL OR TRIM(value) = '');
UPDATE app_config SET value = 'Alicea' WHERE key = 'xtream_password' AND (value IS NULL OR TRIM(value) = '');
UPDATE app_config SET value = 'https://t.me/reyzo_official' WHERE key = 'telegram_channel_url' AND (value IS NULL OR TRIM(value) = '');
UPDATE app_config SET value = 'https://t.me/REYZO_Support' WHERE key = 'support_url' AND (value IS NULL OR TRIM(value) = '');
