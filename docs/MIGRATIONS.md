# Migrations

## Principles

- **Ordered, idempotent** schema setup on application startup (CommaFeed uses Liquibase; PRESS uses a small custom runner
  or Flyway-style scripts—pick one in implementation and record here).
- **Version table** `press_schema_version(version INT PRIMARY KEY)` stores a single row or one row per applied script;
  simplest: single row `current_version`.
- All DDL lives under `backend/src/main/resources/db/migration/` as `V001__init.sql`, `V002__....sql`, etc.
  ([V002__subscription_filter.sql](db/V002__subscription_filter.sql) adds `feed_subscription.filter`.)
- **Canonical first script** is maintained in-repo at [db/V001__init.sql](db/V001__init.sql); copy it into the backend
  module when created and keep them identical until a single-source automation exists.

## Startup sequence

1. Open JDBC connection; create `press_schema_version` if missing.
2. Read `current_version` (default 0).
3. Apply all scripts where `script_id > current_version` in order inside a transaction each.
4. Update version row.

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
