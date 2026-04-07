ALTER TABLE user_settings
  ADD COLUMN IF NOT EXISTS preview_auto_read_delay_seconds INT NOT NULL DEFAULT 3;

ALTER TABLE user_settings
  ADD COLUMN IF NOT EXISTS preview_max_chars INT NOT NULL DEFAULT 2000;

ALTER TABLE user_settings
  ADD COLUMN IF NOT EXISTS preview_include_images BOOLEAN NOT NULL DEFAULT TRUE;
