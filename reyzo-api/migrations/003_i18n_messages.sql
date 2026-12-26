-- REYZO Migration 003: Multilingual (AR / EN / FR) Messages for App Config & In-App Notifications

ALTER TABLE notifications ADD COLUMN i18n_json TEXT NOT NULL DEFAULT '{}';

INSERT OR IGNORE INTO app_config (key, value, updated_at, updated_by) VALUES
  ('maintenance_message_en', 'REYZO is currently undergoing maintenance to improve your experience. We will be back shortly!', 0, 'system'),
  ('maintenance_message_fr', 'REYZO est actuellement en maintenance pour améliorer votre expérience. Nous revenons très vite !', 0, 'system'),
  ('update_message_en', 'A new version of REYZO is available with improvements and new features.', 0, 'system'),
  ('update_message_fr', 'Une nouvelle version de REYZO est disponible avec des améliorations et de nouvelles fonctionnalités.', 0, 'system'),
  ('announcement_text_en', '', 0, 'system'),
  ('announcement_text_fr', '', 0, 'system');
