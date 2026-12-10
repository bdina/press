# Migrations

## Principles

- **Ordered, idempotent** schema setup on application startup implemented via `SchemaMigrationRunner` using versioned SQL scripts.
- **Version table** `press_schema_version(version INT PRIMARY KEY)` records each successfully applied migration version.
- All DDL lives under `backend/src/main/resources/db/migration/` as `V001__init.sql`, `V002__subscription_filter.sql`, etc.
- **`docs/db/` mirror**: the same `V00N__*.sql` filenames are kept under [docs/db/](db/) (V001 through V010 as of this
  writing) so documentation and code stay aligned; update both places when adding a migration.

## Startup sequence

1. Open JDBC connection; create `press_schema_version` if missing.
2. Read applied migration versions from `press_schema_version`.
3. Check and apply unapplied scripts in sequence inside a single transaction:
   - Run DDL script via `org.h2.tools.RunScript`.
   - Record applied version in `press_schema_version`.
4. Commit transaction upon success, or roll back and log error on failure.

## Migration catalog

| Version | Migration Script | Description & Schema Changes |
|---------|------------------|------------------------------|
| 1 | `V001__init.sql` | Initial schema setup: `press_schema_version`, `press_user`, `user_role`, `user_settings`, `feed_category`, `feed`, `feed_subscription`, `feed_entry`, `feed_entry_content`, `feed_entry_status`, and `feed_entry_tag`. |
| 2 | `V002__subscription_filter.sql` | Adds `filter VARCHAR(1024)` column to `feed_subscription` for user-defined per-subscription entry keyword filtering. |
| 3 | `V003__user_settings_preview_options.sql` | Adds entry preview preferences to `user_settings`: `preview_auto_read_delay_seconds` (default 3), `preview_max_chars` (default 2000), and `preview_include_images` (default true). |
| 4 | `V004_press_user_profile_expiry.sql` | Adds user profile and auth management columns to `press_user`: `full_name VARCHAR(512)` and `password_change_required BOOLEAN NOT NULL DEFAULT FALSE`. |
| 5 | `V005__reader_api_password.sql` | Adds dedicated Google Reader API credentials to `press_user`: `reader_api_password_hash VARBINARY(1024)` and `reader_api_salt VARBINARY(256)`. |
| 6 | `V006__preview_auto_read_default.sql` | Updates default value of `user_settings.preview_auto_read_delay_seconds` from 3 to 2 seconds. |
| 7 | `V007__greader_session.sql` | Creates `greader_session` table (`auth_key`, `user_id`, `created_at`, `action_token`) and index `idx_greader_session_user` for Google Reader API session authentication. |
| 8 | `V008__tree_root_label.sql` | Adds `tree_root_label VARCHAR(512)` column to `user_settings` to allow customizing the label of the synthetic root category. |
| 9 | `V009__entry_listing_indexes.sql` | Adds performance indexes: `idx_feed_entry_feed_inserted_at` on `feed_entry(feed_id, inserted_at)`, `idx_fes_user_entry` on `feed_entry_status(user_id, entry_id)`, and `idx_fes_user_starred` on `feed_entry_status(user_id, starred)`. |
| 10 | `V010__uuid_resource_ids.sql` | Migrates primary and foreign keys for `press_user`, `feed_category`, `feed`, and `feed_subscription` (and all referencing FK columns across `user_role`, `user_settings`, `greader_session`, `feed_entry`, `feed_entry_status`, `feed_entry_tag`) from `BIGINT` identity keys to native H2 `UUID` (RFC 9562 UUIDv7 via `RANDOM_UUID(7)`), preserving existing configuration, posts, statuses, and tags in-place while keeping `feed_entry.id` and `feed_entry_status.id` as `BIGINT` for Google Reader / NetNewsWire compatibility. |

### Post-V010 note for Google Reader / NetNewsWire clients

Because `V010` changes subscription stream identifiers from integer `feed/<id>` values to UUIDv7 `feed/<uuid>` values while preserving `feed_entry_status.id`, existing Google Reader / FreshRSS clients (such as NetNewsWire) may retain locally cached articles tied to removed integer `feed/<id>` keys. If unread counts appear out of sync after upgrading an existing database through `V010`, remove and re-add the FreshRSS account in the client once to rebuild its local feed-to-article mapping cleanly (or click **Mark all as read** in the Press web UI for older items; all newly synced articles use the new `feed/<uuid>` identifiers automatically).

## H2 specifics

- Use **FILE** database for persistence: `jdbc:h2:./data/press` (relative to working directory).
- Consider `MODE=PostgreSQL` only if SQL must port; otherwise plain H2 ANSI.
- **DEFRAG** or periodic `SHUTDOWN COMPACT` optional for long-running instances.

## Rollback policy

- MVP: **forward-only** migrations; fix forward with new scripts.
- Document breaking changes in `docs/DATA_MODEL.md` and bump OpenAPI only when API changes.

## CommaFeed parity

CommaFeed aggregates Liquibase changelogs in `migrations.xml`; PRESS keeps the same **conceptual** ordering:

1. users and roles
2. settings
3. categories
4. feeds and subscriptions
5. entries and content
6. entry status
7. tags

## CrispDb transition

When moving to CrispDb CDB:

- Freeze JDBC migration chain at version **N**.
- Introduce `cdb` repository package implementing the same traits.
- Run one-off **export/import** or dual-write phase (out of MVP scope); document in a future ADR.

