-- REYZO Admin Panel Migration (002_admin_panel.sql)
-- Adds RBAC roles, ban system, remote app_config, content management tables,
-- in-app notifications, and security audit_logs to reyzo-db (Cloudflare D1).

ALTER TABLE users ADD COLUMN role TEXT NOT NULL DEFAULT 'USER';
ALTER TABLE users ADD COLUMN is_banned INTEGER NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN ban_reason TEXT NOT NULL DEFAULT '';
ALTER TABLE users ADD COLUMN banned_at INTEGER NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN last_login_at INTEGER NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_users_role ON users(role);
CREATE INDEX IF NOT EXISTS idx_users_banned ON users(is_banned);

-- Promote owner account to SUPER_ADMIN if it already exists
UPDATE users SET role = 'SUPER_ADMIN', is_banned = 0, ban_reason = '' WHERE LOWER(email) = 'reyzonsupport@gmail.com';

-- Remote App Configuration (Key-Value in D1)
CREATE TABLE IF NOT EXISTS app_config (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL DEFAULT '',
  updated_at INTEGER NOT NULL DEFAULT 0,
  updated_by TEXT NOT NULL DEFAULT ''
);

INSERT OR IGNORE INTO app_config (key, value, updated_at, updated_by) VALUES
  ('maintenance_mode', 'false', 0, 'system'),
  ('maintenance_message', 'التطبيق في وضع الصيانة حالياً لتقديم تجربة أفضل. سنعود قريباً!', 0, 'system'),
  ('min_version_code', '1', 0, 'system'),
  ('latest_version_name', '2.8.0', 0, 'system'),
  ('force_update', 'false', 0, 'system'),
  ('update_url', 'https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/latest', 0, 'system'),
  ('update_message', 'يتوفر إصدار جديد من REYZO مع تحسينات وميزات جديدة.', 0, 'system'),
  ('announcement_text', '', 0, 'system'),
  ('ads_enabled', 'true', 0, 'system'),
  ('ad_url', 'https://www.google.com', 0, 'system'),
  ('ad_seconds', '10', 0, 'system'),
  ('banner_badge', '🔥 LIVE', 0, 'system'),
  ('banner_title', 'REYZO Cinema & Live', 0, 'system'),
  ('banner_stream_id', '6171', 0, 'system'),
  ('xtream_host', '', 0, 'system'),
  ('xtream_username', '', 0, 'system'),
  ('xtream_password', '', 0, 'system'),
  ('feature_flags', '{"watch_together_enabled":true,"registration_enabled":true,"guest_mode_enabled":true,"google_signin_enabled":true}', 0, 'system');

-- Live TV Categories & Channels (Phase 2 ready)
CREATE TABLE IF NOT EXISTS live_categories (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  icon_url TEXT NOT NULL DEFAULT '',
  sort_order INTEGER NOT NULL DEFAULT 0,
  is_hidden INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS live_channels (
  id TEXT PRIMARY KEY,
  category_id TEXT NOT NULL,
  name TEXT NOT NULL,
  logo_url TEXT NOT NULL DEFAULT '',
  sources_json TEXT NOT NULL DEFAULT '[]',
  sort_order INTEGER NOT NULL DEFAULT 0,
  is_hidden INTEGER NOT NULL DEFAULT 0,
  is_broken INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_live_channels_cat ON live_channels(category_id, sort_order);

-- VOD Overrides (Hide broken titles or inject custom direct streams — Phase 2 ready)
CREATE TABLE IF NOT EXISTS vod_overrides (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  tmdb_id TEXT NOT NULL,
  media_type TEXT NOT NULL DEFAULT 'movie',
  title TEXT NOT NULL DEFAULT '',
  is_hidden INTEGER NOT NULL DEFAULT 0,
  custom_streams_json TEXT NOT NULL DEFAULT '[]',
  note TEXT NOT NULL DEFAULT '',
  updated_at INTEGER NOT NULL,
  updated_by TEXT NOT NULL DEFAULT '',
  UNIQUE(tmdb_id, media_type)
);

-- In-App Notifications (Global or Targeted — Phase 3 ready)
CREATE TABLE IF NOT EXISTS notifications (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  title TEXT NOT NULL,
  body TEXT NOT NULL,
  type TEXT NOT NULL DEFAULT 'INFO',
  target_user_key TEXT NOT NULL DEFAULT '',
  action_url TEXT NOT NULL DEFAULT '',
  is_active INTEGER NOT NULL DEFAULT 1,
  expires_at INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  created_by TEXT NOT NULL DEFAULT ''
);

CREATE INDEX IF NOT EXISTS idx_notifications_active ON notifications(is_active, target_user_key, created_at DESC);

CREATE TABLE IF NOT EXISTS notification_reads (
  notification_id INTEGER NOT NULL,
  user_key TEXT NOT NULL,
  read_at INTEGER NOT NULL,
  PRIMARY KEY (notification_id, user_key)
);

-- Security Audit Logs (Tracks every admin action)
CREATE TABLE IF NOT EXISTS audit_logs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  admin_id INTEGER NOT NULL DEFAULT 0,
  admin_email TEXT NOT NULL,
  admin_role TEXT NOT NULL,
  action TEXT NOT NULL,
  target_type TEXT NOT NULL DEFAULT '',
  target_id TEXT NOT NULL DEFAULT '',
  details_json TEXT NOT NULL DEFAULT '{}',
  ip_address TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_created ON audit_logs(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_action ON audit_logs(action, created_at DESC);
