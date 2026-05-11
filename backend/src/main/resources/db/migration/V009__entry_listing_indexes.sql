CREATE INDEX idx_feed_entry_feed_inserted_at ON feed_entry (feed_id, inserted_at);
CREATE INDEX idx_fes_user_entry ON feed_entry_status (user_id, entry_id);
CREATE INDEX idx_fes_user_starred ON feed_entry_status (user_id, starred);
