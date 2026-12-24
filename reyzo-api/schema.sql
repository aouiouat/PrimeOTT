-- REYZO Unified Backend (reyzo-api) — Cloudflare D1 SQLite Schema
-- Zero-KV permanent storage: Users (PBKDF2 hashed passwords), Friends, Requests, Invites, Avatars, Password Resets.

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
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_users_email ON users(email);
CREATE INDEX IF NOT EXISTS idx_users_username ON users(username);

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
