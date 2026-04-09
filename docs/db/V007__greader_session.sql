CREATE TABLE greader_session (
  auth_key VARCHAR(512) NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  action_token VARCHAR(256),
  CONSTRAINT fk_greader_session_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE
);

CREATE INDEX idx_greader_session_user ON greader_session (user_id);
