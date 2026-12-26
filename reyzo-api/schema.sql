-- REYZO Unified Backend (reyzo-api) — Cloudflare D1 SQLite Schema (Complete)
-- Zero-KV permanent storage: Users (PBKDF2 + RBAC + Ban), Friends, Requests, Invites,
-- Avatars, Password Resets, Remote App Config, Live Catalog, VOD Overrides, Notifications, Audit Logs.

CREATE TABLE IF NOT EXISTS users (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  email TEXT NOT NULL UNIQUE,
  username TEXT NOT NULL UNIQUE,
  full_name TEXT NOT NULL,
  password_hash TEXT NOT NULL DEFAULT '',
  has_password INTEGER NOT NULL DEFAULT 0,
  google_sub TEXT NOT NULL DEFAULT '',
  avatar TEXT NOT NULL DEFAULT '👑',
  avatar_b64 TEXT NOT NULL DEFAULT '',
  photo_uri TEXT NOT NULL DEFAULT '',
  pref_quality_idx INTEGER NOT NULL DEFAULT 0,
  notif_enabled INTEGER NOT NULL DEFAULT 1,
  voice_clear INTEGER NOT NULL DEFAULT 1,
  auto_audio INTEGER NOT NULL DEFAULT 1,
  app_lang TEXT NOT NULL DEFAULT 'ar',
  role TEXT NOT NULL DEFAULT 'USER',
  is_banned INTEGER NOT NULL DEFAULT 0,
  ban_reason TEXT NOT NULL DEFAULT '',
  banned_at INTEGER NOT NULL DEFAULT 0,
  last_login_at INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_users_email ON users(email);
CREATE INDEX IF NOT EXISTS idx_users_username ON users(username);
CREATE INDEX IF NOT EXISTS idx_users_role ON users(role);
CREATE INDEX IF NOT EXISTS idx_users_banned ON users(is_banned);

CREATE TABLE IF NOT EXISTS friendships (
  user_key TEXT NOT NULL,
  friend_key TEXT NOT NULL,
  friend_display_name TEXT NOT NULL DEFAULT '',
  friend_email TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  PRIMARY KEY (user_key, friend_key)
);

CREATE INDEX IF NOT EXISTS idx_friendships_user ON friendships(user_key);

CREATE TABLE IF NOT EXISTS friend_requests (
  to_user_key TEXT NOT NULL,
  from_user_key TEXT NOT NULL,
  from_display_name TEXT NOT NULL DEFAULT '',
  from_email TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  PRIMARY KEY (to_user_key, from_user_key)
);

CREATE INDEX IF NOT EXISTS idx_friend_requests_to ON friend_requests(to_user_key, created_at DESC);

CREATE TABLE IF NOT EXISTS room_invites (
  invite_id TEXT PRIMARY KEY,
  to_user_key TEXT NOT NULL,
  from_user_key TEXT NOT NULL,
  from_display_name TEXT NOT NULL DEFAULT '',
  room_code TEXT NOT NULL,
  room_name TEXT NOT NULL DEFAULT '',
  stream_title TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_room_invites_to ON room_invites(to_user_key, created_at DESC);

CREATE TABLE IF NOT EXISTS password_resets (
  email TEXT PRIMARY KEY,
  code_hash TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  expires_at INTEGER NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS app_config (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL DEFAULT '',
  updated_at INTEGER NOT NULL DEFAULT 0,
  updated_by TEXT NOT NULL DEFAULT ''
);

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
