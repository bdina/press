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
- Parameters: **310,000 iterations** as a modern default (tune if login latency is an issue); document final constants in
  `UserService` or `PasswordService` when implemented.
- Never log passwords or hashes; use timing-safe comparison where applicable.

## Tables

### `press_schema_version`

| Column | Type | Notes |
|--------|------|-------|
| version | INT PRIMARY KEY | Monotonic applied migration id. |

### `press_user`

**Note**: Table name avoids H2 reserved word `USER`. Domain model is still *User*.

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| name | VARCHAR(255) NOT NULL UNIQUE | Login. |
| email | VARCHAR(512) | Nullable if allowed. |
| password_hash | VARBINARY NOT NULL | PBKDF2 output. |
| salt | VARBINARY NOT NULL | Random per user. |
| api_key | VARCHAR(64) | Nullable until generated. |
| disabled | BOOLEAN NOT NULL DEFAULT FALSE | |
| created | TIMESTAMP NOT NULL | |
| last_login | TIMESTAMP | |
| last_force_refresh | TIMESTAMP | |

### `user_role`

| Column | Type | Notes |
|--------|------|-------|
| user_id | BIGINT NOT NULL FK press_user(id) | |
| role | VARCHAR(32) NOT NULL | `ADMIN`, `USER`. |
| PK | (user_id, role) | |

### `user_settings`

| Column | Type | Notes |
|--------|------|-------|
| user_id | BIGINT PK FK | |
| reading_mode | VARCHAR(16) NOT NULL | e.g. `UNREAD`, `ALL`. |
| reading_order | VARCHAR(16) NOT NULL | `ASC`, `DESC`. |
| show_read | BOOLEAN NOT NULL | |
| scroll_marks | BOOLEAN NOT NULL | |
| scroll_speed | INT | |
| scroll_mode | VARCHAR(32) | |
| language | VARCHAR(16) | |
| custom_css | CLOB | |
| custom_js | CLOB | |
| primary_color | VARCHAR(32) | |
| tree_root_label | VARCHAR(512) | Nullable; default display for synthetic category root (`id=all`) is **Press** when unset. |

### `feed_category`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| user_id | BIGINT NOT NULL FK | |
| parent_id | BIGINT FK feed_category(id) | Nullable root. |
| name | VARCHAR(512) NOT NULL | |
| position | INT NOT NULL DEFAULT 0 | |
| collapsed | BOOLEAN NOT NULL DEFAULT FALSE | |

Indexes: `(user_id, parent_id, position)`.

### `feed`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| rss_url | VARCHAR(4096) NOT NULL | Canonical URL after redirects. |
| link | VARCHAR(4096) | Site link from feed metadata. |
| title | VARCHAR(1024) | |
| last_refresh | TIMESTAMP | |
| message | VARCHAR(2048) | Last OK or error summary. |
| error_count | INT NOT NULL DEFAULT 0 | |

Unique: `(rss_url)`.

### `feed_subscription`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| user_id | BIGINT NOT NULL FK | |
| feed_id | BIGINT NOT NULL FK feed(id) | |
| category_id | BIGINT FK feed_category(id) | Nullable uncategorized. |
| title | VARCHAR(1024) NOT NULL | User-visible. |
| position | INT NOT NULL DEFAULT 0 | Order among siblings. |
| last_force_refresh | TIMESTAMP | User-driven throttle anchor. |
| filter | VARCHAR(1024) | Optional keyword substring; limits listed entries to title/content matches (see V002 migration). |

Indexes: `(user_id, category_id, position)`, unique `(user_id, feed_id)` so each user subscribes once per canonical feed.

### `feed_entry`

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | |
| feed_id | BIGINT NOT NULL FK | |
| guid | VARCHAR(2048) NOT NULL | Normalized id from item. |
| url | VARCHAR(4096) | Entry link. |
| author | VARCHAR(1024) | |
| published | TIMESTAMP | |
| inserted_at | TIMESTAMP NOT NULL | When first seen. |

Unique: `(feed_id, guid)`.

### `feed_entry_content`

| Column | Type | Notes |
|--------|------|-------|
| entry_id | BIGINT PK FK feed_entry(id) | |
| title | VARCHAR(2048) | |
| content | CLOB | Sanitized HTML or text. |
| content_mime | VARCHAR(64) | |

### `feed_entry_status`

Per-user read/star state for an entry within a subscription (CommaFeed models linkage to subscription).

| Column | Type | Notes |
|--------|------|-------|
| id | BIGINT GENERATED ALWAYS AS IDENTITY PK | **Returned as `Entry.id` in API.** |
| user_id | BIGINT NOT NULL FK | |
| subscription_id | BIGINT NOT NULL FK feed_subscription(id) | |
| entry_id | BIGINT NOT NULL FK feed_entry(id) | |
| is_read | BOOLEAN NOT NULL DEFAULT FALSE | **DB column**; map to JSON field `read` in API responses. |
| starred | BOOLEAN NOT NULL DEFAULT FALSE | |
| inserted_at | TIMESTAMP NOT NULL | |

`read` is **not** used as a column name (H2 reserved word). SQL filters use `is_read`; OpenAPI `Entry.read` stays unchanged.

Unique: `(user_id, subscription_id, entry_id)`.

Indexes: queries by subscription + `is_read` + sort key (published via join to `feed_entry`).

### `feed_entry_tag`

| Column | Type | Notes |
|--------|------|-------|
| user_id | BIGINT NOT NULL | |
| entry_id | BIGINT NOT NULL | FK `feed_entry(id)`; align joins with CommaFeed tag semantics. |
| tag | VARCHAR(255) NOT NULL | |
| PK | (user_id, entry_id, tag) | |

## Repository boundaries (CrispDb-ready)

Define traits in `backend`:

- `UserRepository`, `UserSettingsRepository`, `RoleRepository`
- `CategoryRepository`, `SubscriptionRepository`, `FeedRepository`
- `EntryRepository`, `EntryStatusRepository`, `TagRepository`
- `SchemaMigration`

JDBC implementations live in `backend/.../jdbc`. Swapping to CrispDb replaces **only** these classes plus migration boot.

## Listing queries (requirements)

- **Feed entries**: filter by subscription, `is_read` / `readType` in API, optional keyword search on title/content, sort by
  published desc/asc, offset paging (MVP).
- **Category all**: union subscriptions in category subtree; same filters.
- **Starred**: `starred = true` on status for user.

## Full-text search (MVP)

Optional: H2 fulltext or LIKE-based search; document choice in migration notes. MVP may use **SQL LIKE** per keyword token
(CommaFeed-style behavior approximation).
