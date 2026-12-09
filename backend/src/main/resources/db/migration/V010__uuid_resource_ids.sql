-- Migrate core resource identifiers (press_user, feed_category, feed, feed_subscription)
-- from BIGINT IDENTITY sequences to RFC 9562 UUIDv7 keys while preserving feed_entry.id
-- and feed_entry_status.id as BIGINT for Google Reader / FreshRSS 64-bit item ID compatibility.

ALTER TABLE press_user ADD COLUMN uuid_id UUID;
UPDATE press_user SET uuid_id = RANDOM_UUID(7);

ALTER TABLE feed_category ADD COLUMN uuid_id UUID;
UPDATE feed_category SET uuid_id = RANDOM_UUID(7);

ALTER TABLE feed ADD COLUMN uuid_id UUID;
UPDATE feed SET uuid_id = RANDOM_UUID(7);

ALTER TABLE feed_subscription ADD COLUMN uuid_id UUID;
UPDATE feed_subscription SET uuid_id = RANDOM_UUID(7);

ALTER TABLE user_role ADD COLUMN user_uuid UUID;
UPDATE user_role ur SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = ur.user_id);

ALTER TABLE user_settings ADD COLUMN user_uuid UUID;
UPDATE user_settings us SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = us.user_id);

ALTER TABLE greader_session ADD COLUMN user_uuid UUID;
UPDATE greader_session gs SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = gs.user_id);

ALTER TABLE feed_category ADD COLUMN user_uuid UUID;
ALTER TABLE feed_category ADD COLUMN parent_uuid UUID;
UPDATE feed_category fc SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = fc.user_id);
UPDATE feed_category fc SET parent_uuid = (SELECT p.uuid_id FROM feed_category p WHERE p.id = fc.parent_id) WHERE fc.parent_id IS NOT NULL;

ALTER TABLE feed_subscription ADD COLUMN user_uuid UUID;
ALTER TABLE feed_subscription ADD COLUMN feed_uuid UUID;
ALTER TABLE feed_subscription ADD COLUMN category_uuid UUID;
UPDATE feed_subscription fs SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = fs.user_id);
UPDATE feed_subscription fs SET feed_uuid = (SELECT f.uuid_id FROM feed f WHERE f.id = fs.feed_id);
UPDATE feed_subscription fs SET category_uuid = (SELECT c.uuid_id FROM feed_category c WHERE c.id = fs.category_id) WHERE fs.category_id IS NOT NULL;

ALTER TABLE feed_entry ADD COLUMN feed_uuid UUID;
UPDATE feed_entry fe SET feed_uuid = (SELECT f.uuid_id FROM feed f WHERE f.id = fe.feed_id);

ALTER TABLE feed_entry_status ADD COLUMN user_uuid UUID;
ALTER TABLE feed_entry_status ADD COLUMN subscription_uuid UUID;
UPDATE feed_entry_status fes SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = fes.user_id);
UPDATE feed_entry_status fes SET subscription_uuid = (SELECT fs.uuid_id FROM feed_subscription fs WHERE fs.id = fes.subscription_id);

ALTER TABLE feed_entry_tag ADD COLUMN user_uuid UUID;
UPDATE feed_entry_tag fet SET user_uuid = (SELECT u.uuid_id FROM press_user u WHERE u.id = fet.user_id);

-- Drop foreign keys referencing old BIGINT columns
ALTER TABLE user_role DROP CONSTRAINT fk_user_role_user;
ALTER TABLE user_settings DROP CONSTRAINT fk_user_settings_user;
ALTER TABLE greader_session DROP CONSTRAINT fk_greader_session_user;
ALTER TABLE feed_category DROP CONSTRAINT fk_feed_category_user;
ALTER TABLE feed_category DROP CONSTRAINT fk_feed_category_parent;
ALTER TABLE feed_subscription DROP CONSTRAINT fk_feed_subscription_user;
ALTER TABLE feed_subscription DROP CONSTRAINT fk_feed_subscription_feed;
ALTER TABLE feed_subscription DROP CONSTRAINT fk_feed_subscription_category;
ALTER TABLE feed_entry DROP CONSTRAINT fk_feed_entry_feed;
ALTER TABLE feed_entry_status DROP CONSTRAINT fk_fes_user;
ALTER TABLE feed_entry_status DROP CONSTRAINT fk_fes_subscription;
ALTER TABLE feed_entry_tag DROP CONSTRAINT fk_fet_user;

-- Drop unique constraints and indexes referencing old BIGINT columns
DROP INDEX idx_greader_session_user;
DROP INDEX idx_feed_category_user_parent_pos;
DROP INDEX idx_feed_subscription_user_cat_pos;
DROP INDEX uq_feed_subscription_user_feed;
ALTER TABLE feed_entry DROP CONSTRAINT uq_feed_entry_feed_guid;
DROP INDEX idx_feed_entry_feed_published;
DROP INDEX idx_feed_entry_feed_inserted_at;
ALTER TABLE feed_entry_status DROP CONSTRAINT uq_fes_user_sub_entry;
DROP INDEX idx_fes_user_subscription_read;
DROP INDEX idx_fes_user_entry;
DROP INDEX idx_fes_user_starred;

-- Drop primary keys on tables whose PK columns change
ALTER TABLE user_role DROP PRIMARY KEY;
ALTER TABLE user_settings DROP PRIMARY KEY;
ALTER TABLE feed_entry_tag DROP PRIMARY KEY;
ALTER TABLE feed_subscription DROP PRIMARY KEY;
ALTER TABLE feed_category DROP PRIMARY KEY;
ALTER TABLE feed DROP PRIMARY KEY;
ALTER TABLE press_user DROP PRIMARY KEY;

-- Swap columns from BIGINT to UUID
ALTER TABLE press_user DROP COLUMN id;
ALTER TABLE press_user ALTER COLUMN uuid_id RENAME TO id;
ALTER TABLE press_user ALTER COLUMN id SET NOT NULL;

ALTER TABLE user_role DROP COLUMN user_id;
ALTER TABLE user_role ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE user_role ALTER COLUMN user_id SET NOT NULL;

ALTER TABLE user_settings DROP COLUMN user_id;
ALTER TABLE user_settings ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE user_settings ALTER COLUMN user_id SET NOT NULL;

ALTER TABLE greader_session DROP COLUMN user_id;
ALTER TABLE greader_session ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE greader_session ALTER COLUMN user_id SET NOT NULL;

ALTER TABLE feed_category DROP COLUMN id;
ALTER TABLE feed_category DROP COLUMN user_id;
ALTER TABLE feed_category DROP COLUMN parent_id;
ALTER TABLE feed_category ALTER COLUMN uuid_id RENAME TO id;
ALTER TABLE feed_category ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE feed_category ALTER COLUMN parent_uuid RENAME TO parent_id;
ALTER TABLE feed_category ALTER COLUMN id SET NOT NULL;
ALTER TABLE feed_category ALTER COLUMN user_id SET NOT NULL;

ALTER TABLE feed DROP COLUMN id;
ALTER TABLE feed ALTER COLUMN uuid_id RENAME TO id;
ALTER TABLE feed ALTER COLUMN id SET NOT NULL;

ALTER TABLE feed_subscription DROP COLUMN id;
ALTER TABLE feed_subscription DROP COLUMN user_id;
ALTER TABLE feed_subscription DROP COLUMN feed_id;
ALTER TABLE feed_subscription DROP COLUMN category_id;
ALTER TABLE feed_subscription ALTER COLUMN uuid_id RENAME TO id;
ALTER TABLE feed_subscription ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE feed_subscription ALTER COLUMN feed_uuid RENAME TO feed_id;
ALTER TABLE feed_subscription ALTER COLUMN category_uuid RENAME TO category_id;
ALTER TABLE feed_subscription ALTER COLUMN id SET NOT NULL;
ALTER TABLE feed_subscription ALTER COLUMN user_id SET NOT NULL;
ALTER TABLE feed_subscription ALTER COLUMN feed_id SET NOT NULL;

ALTER TABLE feed_entry DROP COLUMN feed_id;
ALTER TABLE feed_entry ALTER COLUMN feed_uuid RENAME TO feed_id;
ALTER TABLE feed_entry ALTER COLUMN feed_id SET NOT NULL;

ALTER TABLE feed_entry_status DROP COLUMN user_id;
ALTER TABLE feed_entry_status DROP COLUMN subscription_id;
ALTER TABLE feed_entry_status ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE feed_entry_status ALTER COLUMN subscription_uuid RENAME TO subscription_id;
ALTER TABLE feed_entry_status ALTER COLUMN user_id SET NOT NULL;
ALTER TABLE feed_entry_status ALTER COLUMN subscription_id SET NOT NULL;

ALTER TABLE feed_entry_tag DROP COLUMN user_id;
ALTER TABLE feed_entry_tag ALTER COLUMN user_uuid RENAME TO user_id;
ALTER TABLE feed_entry_tag ALTER COLUMN user_id SET NOT NULL;

-- Recreate primary keys
ALTER TABLE press_user ADD PRIMARY KEY (id);
ALTER TABLE user_role ADD PRIMARY KEY (user_id, role);
ALTER TABLE user_settings ADD PRIMARY KEY (user_id);
ALTER TABLE feed_category ADD PRIMARY KEY (id);
ALTER TABLE feed ADD PRIMARY KEY (id);
ALTER TABLE feed_subscription ADD PRIMARY KEY (id);
ALTER TABLE feed_entry_tag ADD PRIMARY KEY (user_id, entry_id, tag);

-- Recreate foreign keys
ALTER TABLE user_role ADD CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;
ALTER TABLE user_settings ADD CONSTRAINT fk_user_settings_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;
ALTER TABLE greader_session ADD CONSTRAINT fk_greader_session_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;
ALTER TABLE feed_category ADD CONSTRAINT fk_feed_category_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;
ALTER TABLE feed_category ADD CONSTRAINT fk_feed_category_parent FOREIGN KEY (parent_id) REFERENCES feed_category(id) ON DELETE SET NULL;
ALTER TABLE feed_subscription ADD CONSTRAINT fk_feed_subscription_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;
ALTER TABLE feed_subscription ADD CONSTRAINT fk_feed_subscription_feed FOREIGN KEY (feed_id) REFERENCES feed(id) ON DELETE CASCADE;
ALTER TABLE feed_subscription ADD CONSTRAINT fk_feed_subscription_category FOREIGN KEY (category_id) REFERENCES feed_category(id) ON DELETE SET NULL;
ALTER TABLE feed_entry ADD CONSTRAINT fk_feed_entry_feed FOREIGN KEY (feed_id) REFERENCES feed(id) ON DELETE CASCADE;
ALTER TABLE feed_entry_status ADD CONSTRAINT fk_fes_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;
ALTER TABLE feed_entry_status ADD CONSTRAINT fk_fes_subscription FOREIGN KEY (subscription_id) REFERENCES feed_subscription(id) ON DELETE CASCADE;
ALTER TABLE feed_entry_tag ADD CONSTRAINT fk_fet_user FOREIGN KEY (user_id) REFERENCES press_user(id) ON DELETE CASCADE;

-- Recreate unique constraints and indexes
CREATE INDEX idx_greader_session_user ON greader_session (user_id);
CREATE INDEX idx_feed_category_user_parent_pos ON feed_category (user_id, parent_id, position);
CREATE INDEX idx_feed_subscription_user_cat_pos ON feed_subscription (user_id, category_id, position);
CREATE UNIQUE INDEX uq_feed_subscription_user_feed ON feed_subscription (user_id, feed_id);
ALTER TABLE feed_entry ADD CONSTRAINT uq_feed_entry_feed_guid UNIQUE (feed_id, guid);
CREATE INDEX idx_feed_entry_feed_published ON feed_entry (feed_id, published);
CREATE INDEX idx_feed_entry_feed_inserted_at ON feed_entry (feed_id, inserted_at);
ALTER TABLE feed_entry_status ADD CONSTRAINT uq_fes_user_sub_entry UNIQUE (user_id, subscription_id, entry_id);
CREATE INDEX idx_fes_user_subscription_read ON feed_entry_status (user_id, subscription_id, is_read);
CREATE INDEX idx_fes_user_entry ON feed_entry_status (user_id, entry_id);
CREATE INDEX idx_fes_user_starred ON feed_entry_status (user_id, starred);
