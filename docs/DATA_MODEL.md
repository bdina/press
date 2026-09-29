# Data model (H2, MVP)

Schema targets **H2** file-backed storage first. Table and column names are **lowercase** for fewer quoting surprises.
IDs are **BIGINT** identity keys unless noted.

**Canonical DDL**: the same versioned files live in [docs/db/](db/) (for human review) and
`backend/src/main/resources/db/migration/` (what the app runs); keep them identical per [MIGRATIONS.md](MIGRATIONS.md).

## Entity relationship (conceptual)

```mermaid
erDiagram
  PRESS_USER ||--o{ USER_ROLE : has
  PRESS_USER ||--o| USER_SETTINGS : has
  PRESS_USER ||--o{ GREADER_SESSION : has
  PRESS_USER ||--o{ FEED_CATEGORY : owns
  PRESS_USER ||--o{ FEED_SUBSCRIPTION : owns
  FEED ||--o{ FEED_SUBSCRIPTION : referenced_by
  FEED_CATEGORY ||--o{ FEED_CATEGORY : parent
  FEED ||--o{ FEED_ENTRY : publishes
  FEED_ENTRY ||--o| FEED_ENTRY_CONTENT : has
  FEED_SUBSCRIPTION ||--o{ FEED_ENTRY_STATUS : tracks
  FEED_ENTRY ||--o{ FEED_ENTRY_STATUS : status_for
  PRESS_USER ||--o{ FEED_ENTRY_TAG : tags
```

## Password storage

- Algorithm: **PBKDF2WithHmacSHA256** (Javax `SecretKeyFactory`), CommaFeed-class compatibility target.
- Store **random salt per user** (`salt` column, VARBINARY); store derived key in `password_hash` (VARBINARY).
- Separate credentials for Google Reader API: `reader_api_salt` and `reader_api_password_hash` allow dedicated client passwords (see V005 migration).
- Parameters: **310,000 iterations** as a modern default (tune if login latency is an issue); implemented in `Passwords.scala`.
- Never log passwords or hashes; use timing-safe comparison where applicable (`MessageDigest.isEqual`).

## Tables

### `press_schema_version`

| Column | Type | Notes |
|--------|------|-------|
| version | INT PRIMARY KEY | Monotonic applied migration id (one row per applied script). |

### `press_user`

**Note**: Table name avoids H2 reserved word `USER`. Domain model is still *User*.

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| name | VARCHAR(255) NOT NULL UNIQUE | Login username (`uq_press_user_name`). |
| email | VARCHAR(512) | Nullable if allowed. |
| password_hash | VARBINARY(1024) NOT NULL | PBKDF2 output. |
| salt | VARBINARY(256) NOT NULL | Random per user. |
| api_key | VARCHAR(64) | Nullable until generated. |
| disabled | BOOLEAN NOT NULL DEFAULT FALSE | |
| created | TIMESTAMP NOT NULL | Default `CURRENT_TIMESTAMP`. |
| last_login | TIMESTAMP | Nullable until first login. |
| last_force_refresh | TIMESTAMP | User-driven feed refresh throttle timestamp. |
| full_name | VARCHAR(512) | Optional user display / profile name (see V004 migration). |
| password_change_required | BOOLEAN NOT NULL DEFAULT FALSE | Administrative flag forcing password change on next login (see V004 migration). |
| reader_api_password_hash | VARBINARY(1024) | PBKDF2 output for dedicated Google Reader API access (see V005 migration). |
| reader_api_salt | VARBINARY(256) | Random salt for dedicated Google Reader API access (see V005 migration). |

### `user_role`

| Column | Type | Notes |
|--------|------|-------|
| user_id | BIGINT NOT NULL FK press_user(id) ON DELETE CASCADE | |
| role | VARCHAR(32) NOT NULL | `ADMIN`, `USER`. |
| PK | (user_id, role) | |

### `user_settings`

| Column | Type | Notes |
|--------|------|-------|
| user_id | BIGINT PK FK press_user(id) ON DELETE CASCADE | |
| reading_mode | VARCHAR(16) NOT NULL | e.g. `UNREAD`, `ALL`. |
| reading_order | VARCHAR(16) NOT NULL | `ASC`, `DESC`. |
| show_read | BOOLEAN NOT NULL DEFAULT TRUE | |
| scroll_marks | BOOLEAN NOT NULL DEFAULT TRUE | |
| scroll_speed | INT | Nullable scroll speed preference. |
| scroll_mode | VARCHAR(32) | Nullable scroll navigation mode. |
| language | VARCHAR(16) | UI language code. |
| custom_css | CLOB | Custom user CSS stylesheet. |
| custom_js | CLOB | Custom user JavaScript snippet. |
| primary_color | VARCHAR(32) | Accent / theme color hex. |
| preview_auto_read_delay_seconds | INT NOT NULL DEFAULT 2 | Delay in seconds before an expanded preview entry is automatically marked read (V003; default adjusted to 2 in V006). |
| preview_max_chars | INT NOT NULL DEFAULT 2000 | Maximum text snippet character length in entry previews (V003). |
| preview_include_images | BOOLEAN NOT NULL DEFAULT TRUE | Whether images are included in preview snippets (V003). |
| tree_root_label | VARCHAR(512) | Nullable; default display for synthetic category root (`id=all`) is **Press** when unset (V008). |

### `feed_category`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| user_id | BIGINT NOT NULL FK press_user(id) ON DELETE CASCADE | |
| parent_id | BIGINT FK feed_category(id) ON DELETE SET NULL | Nullable root. |
| name | VARCHAR(512) NOT NULL | Category title. |
| position | INT NOT NULL DEFAULT 0 | Sibling ordering. |
| collapsed | BOOLEAN NOT NULL DEFAULT FALSE | UI tree expansion state. |

Indexes: `(user_id, parent_id, position)` (`idx_feed_category_user_parent_pos`).

### `feed`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| rss_url | VARCHAR(4096) NOT NULL UNIQUE | Canonical URL after redirects (`uq_feed_rss_url`). |
| link | VARCHAR(4096) | Site link from feed metadata. |
| title | VARCHAR(1024) | Feed title from metadata. |
| last_refresh | TIMESTAMP | Timestamp of last fetch attempt. |
| message | VARCHAR(2048) | Last OK or error summary. |
| error_count | INT NOT NULL DEFAULT 0 | Consecutive fetch failures. |

### `feed_subscription`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| user_id | BIGINT NOT NULL FK press_user(id) ON DELETE CASCADE | |
| feed_id | BIGINT NOT NULL FK feed(id) ON DELETE CASCADE | |
| category_id | BIGINT FK feed_category(id) ON DELETE SET NULL | Nullable uncategorized. |
| title | VARCHAR(1024) NOT NULL | User-visible custom feed title. |
| position | INT NOT NULL DEFAULT 0 | Order among siblings. |
| last_force_refresh | TIMESTAMP | User-driven throttle anchor. |
| filter | VARCHAR(1024) | Optional keyword substring; limits listed entries to title/content matches (case-insensitive substring filter, see V002 migration). |

Indexes: `(user_id, category_id, position)` (`idx_feed_subscription_user_cat_pos`), unique `(user_id, feed_id)` (`uq_feed_subscription_user_feed`) so each user subscribes once per canonical feed.

### `feed_entry`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| feed_id | BIGINT NOT NULL FK feed(id) ON DELETE CASCADE | |
| guid | VARCHAR(2048) NOT NULL | Normalized id from item. |
| url | VARCHAR(4096) | Entry link. |
| author | VARCHAR(1024) | Author name. |
| published | TIMESTAMP | Publication timestamp from item. |
| inserted_at | TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP | Ingestion timestamp when first seen. |

Unique: `(feed_id, guid)` (`uq_feed_entry_feed_guid`).
Indexes:
- `(feed_id, published)` (`idx_feed_entry_feed_published`)
- `(feed_id, inserted_at)` (`idx_feed_entry_feed_inserted_at`, added in V009 for pagination by ingestion time)

### `feed_entry_content`

| Column | Type | Notes |
|--------|------|-------|
| entry_id | BIGINT PK FK feed_entry(id) ON DELETE CASCADE | 1:1 with `feed_entry`. |
| title | VARCHAR(2048) | Cleaned entry title. |
| content | CLOB | Sanitized HTML or text. |
| content_mime | VARCHAR(64) | MIME type (e.g. `text/html`). |

### `feed_entry_status`

Per-user read/star state for an entry within a subscription (CommaFeed models linkage to subscription).

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | **Returned as `Entry.id` in API.** |
| user_id | BIGINT NOT NULL FK press_user(id) ON DELETE CASCADE | |
| subscription_id | BIGINT NOT NULL FK feed_subscription(id) ON DELETE CASCADE | |
| entry_id | BIGINT NOT NULL FK feed_entry(id) ON DELETE CASCADE | |
| is_read | BOOLEAN NOT NULL DEFAULT FALSE | **DB column**; map to JSON field `read` in API responses. |
| starred | BOOLEAN NOT NULL DEFAULT FALSE | User starred flag. |
| inserted_at | TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP | Timestamp status was created. |

`read` is **not** used as a column name (H2 reserved word). SQL filters use `is_read`; OpenAPI `Entry.read` stays unchanged.

Unique: `(user_id, subscription_id, entry_id)` (`uq_fes_user_sub_entry`).
Indexes:
- `(user_id, subscription_id, is_read)` (`idx_fes_user_subscription_read`)
- `(user_id, entry_id)` (`idx_fes_user_entry`, added in V009 for quick status resolution by entry)
- `(user_id, starred)` (`idx_fes_user_starred`, added in V009 for fast starred entry listings)

### `feed_entry_tag`

| Column | Type | Notes |
|--------|------|-------|
| user_id | BIGINT NOT NULL FK press_user(id) ON DELETE CASCADE | |
| entry_id | BIGINT NOT NULL FK feed_entry(id) ON DELETE CASCADE | FK `feed_entry(id)`; align joins with CommaFeed tag semantics. |
| tag | VARCHAR(255) NOT NULL | Normalized tag string. |
| PK | (user_id, entry_id, tag) | |

### `greader_session`

Stores active session tokens for Google Reader API compatibility (e.g. `/accounts/ClientLogin` or `Authorization: GoogleLogin auth=...`).

| Column | Type | Notes |
|--------|------|-------|
| auth_key | VARCHAR(512) NOT NULL PRIMARY KEY | Client session token (`<username>/<random-uuid-hex>`). |
| user_id | BIGINT NOT NULL FK press_user(id) ON DELETE CASCADE | Authenticated user id. |
| created_at | BIGINT NOT NULL | Millisecond epoch timestamp used for TTL expiration checks. |
| action_token | VARCHAR(256) | Optional anti-CSRF / action token for POST mutations. |

Indexes: `(user_id)` (`idx_greader_session_user`).

## Repository boundaries (CrispDb-ready)

Domain repository boundaries are decoupled from the persistence engine:

- `JdbcUserRepository` (`press_user`, `user_role`)
- `JdbcUserSettingsRepository` (`user_settings`)
- `JdbcFeedCategoryRepository` (`feed_category`)
- `JdbcFeedRepository` (`feed`)
- `JdbcFeedSubscriptionRepository` (`feed_subscription`)
- `JdbcFeedEntryRepository` (`feed_entry`, `feed_entry_content`, `feed_entry_status`, `feed_entry_tag`)
- `GReaderSessionStore` (`greader_session`)
- `SchemaMigrationRunner` (`press_schema_version`)

Implementations live in `backend/src/main/scala/press/backend/repository/jdbc` and `press.backend.greader`. Swapping to CrispDb replaces these repository classes and the migration bootloader without impacting the service or routing layers.

## Listing queries (requirements)

- **Feed entries**: filter by subscription, `is_read` / `readType` in API, optional keyword search on title/content, sort by
  published desc/asc, offset paging (MVP).
- **Category all**: union subscriptions in category subtree; same filters.
- **Starred**: `starred = true` on status for user (`idx_fes_user_starred`).

## Full-text search (MVP)

Optional: H2 fulltext or LIKE-based search; document choice in migration notes. MVP uses **SQL LIKE** per keyword token
(CommaFeed-style behavior approximation).

