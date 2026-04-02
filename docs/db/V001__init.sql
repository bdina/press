-- PRESS initial schema (H2). Canonical DDL; copy to backend/src/main/resources/db/migration/V001__init.sql.
-- Applied once by the migration runner. Table press_user avoids H2 reserved word USER.

CREATE TABLE press_schema_version (
  version INT NOT NULL PRIMARY KEY
);

CREATE TABLE press_user (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name VARCHAR(255) NOT NULL,
  email VARCHAR(512),
  password_hash VARBINARY(1024) NOT NULL,
  salt VARBINARY(256) NOT NULL,
  api_key VARCHAR(64),
  disabled BOOLEAN NOT NULL DEFAULT FALSE,
  created TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_login TIMESTAMP,
  last_force_refresh TIMESTAMP,
  CONSTRAINT uq_press_user_name UNIQUE (name)
);

CREATE TABLE user_role (
  user_id BIGINT NOT NULL,
  role VARCHAR(32) NOT NULL,
  PRIMARY KEY (user_id, role),
  CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE
);

CREATE TABLE user_settings (
  user_id BIGINT NOT NULL PRIMARY KEY,
  reading_mode VARCHAR(16) NOT NULL,
  reading_order VARCHAR(16) NOT NULL,
  show_read BOOLEAN NOT NULL DEFAULT TRUE,
  scroll_marks BOOLEAN NOT NULL DEFAULT TRUE,
  scroll_speed INT,
  scroll_mode VARCHAR(32),
  language VARCHAR(16),
  custom_css CLOB,
  custom_js CLOB,
  primary_color VARCHAR(32),
  CONSTRAINT fk_user_settings_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE
);

CREATE TABLE feed_category (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id BIGINT NOT NULL,
  parent_id BIGINT,
  name VARCHAR(512) NOT NULL,
  position INT NOT NULL DEFAULT 0,
  collapsed BOOLEAN NOT NULL DEFAULT FALSE,
  CONSTRAINT fk_feed_category_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE,
  CONSTRAINT fk_feed_category_parent FOREIGN KEY (parent_id) REFERENCES feed_category(id) ON DELETE SET NULL
);

CREATE INDEX idx_feed_category_user_parent_pos ON feed_category (user_id, parent_id, position);

CREATE TABLE feed (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  rss_url VARCHAR(4096) NOT NULL,
  link VARCHAR(4096),
  title VARCHAR(1024),
  last_refresh TIMESTAMP,
  message VARCHAR(2048),
  error_count INT NOT NULL DEFAULT 0,
  CONSTRAINT uq_feed_rss_url UNIQUE (rss_url)
);

CREATE TABLE feed_subscription (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id BIGINT NOT NULL,
  feed_id BIGINT NOT NULL,
  category_id BIGINT,
  title VARCHAR(1024) NOT NULL,
  position INT NOT NULL DEFAULT 0,
  last_force_refresh TIMESTAMP,
  CONSTRAINT fk_feed_subscription_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE,
  CONSTRAINT fk_feed_subscription_feed FOREIGN KEY (feed_id) REFERENCES feed(id) ON DELETE CASCADE,
  CONSTRAINT fk_feed_subscription_category FOREIGN KEY (category_id) REFERENCES feed_category(id) ON DELETE SET NULL
);

CREATE INDEX idx_feed_subscription_user_cat_pos ON feed_subscription (user_id, category_id, position);
CREATE UNIQUE INDEX uq_feed_subscription_user_feed ON feed_subscription (user_id, feed_id);

CREATE TABLE feed_entry (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  feed_id BIGINT NOT NULL,
  guid VARCHAR(2048) NOT NULL,
  url VARCHAR(4096),
  author VARCHAR(1024),
  published TIMESTAMP,
  inserted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_feed_entry_feed FOREIGN KEY (feed_id) REFERENCES feed(id) ON DELETE CASCADE,
  CONSTRAINT uq_feed_entry_feed_guid UNIQUE (feed_id, guid)
);

CREATE INDEX idx_feed_entry_feed_published ON feed_entry (feed_id, published);

CREATE TABLE feed_entry_content (
  entry_id BIGINT NOT NULL PRIMARY KEY,
  title VARCHAR(2048),
  content CLOB,
  content_mime VARCHAR(64),
  CONSTRAINT fk_feed_entry_content_entry FOREIGN KEY (entry_id) REFERENCES feed_entry(id) ON DELETE CASCADE
);

CREATE TABLE feed_entry_status (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id BIGINT NOT NULL,
  subscription_id BIGINT NOT NULL,
  entry_id BIGINT NOT NULL,
  is_read BOOLEAN NOT NULL DEFAULT FALSE,
  starred BOOLEAN NOT NULL DEFAULT FALSE,
  inserted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT fk_fes_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE,
  CONSTRAINT fk_fes_subscription FOREIGN KEY (subscription_id) REFERENCES feed_subscription(id) ON DELETE CASCADE,
  CONSTRAINT fk_fes_entry FOREIGN KEY (entry_id) REFERENCES feed_entry(id) ON DELETE CASCADE,
  CONSTRAINT uq_fes_user_sub_entry UNIQUE (user_id, subscription_id, entry_id)
);

CREATE INDEX idx_fes_user_subscription_read ON feed_entry_status (user_id, subscription_id, is_read);

CREATE TABLE feed_entry_tag (
  user_id BIGINT NOT NULL,
  entry_id BIGINT NOT NULL,
  tag VARCHAR(255) NOT NULL,
  PRIMARY KEY (user_id, entry_id, tag),
  CONSTRAINT fk_fet_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE,
  CONSTRAINT fk_fet_entry FOREIGN KEY (entry_id) REFERENCES feed_entry(id) ON DELETE CASCADE
);
