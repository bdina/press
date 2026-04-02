# ADR 002: Plain JDBC with H2 first

## Status

Accepted

## Context

MVP needs durable storage without heavy ORM; later **CrispDb CDB** should replace internals.

## Decision

- Use **plain JDBC** with small repository traits and SQL in migrations.
- Default database **H2** file-backed for single-node installs.

## Consequences

- All queries are explicit; easier to audit and port to CrispDb.
- Boilerplate higher than Slick/Doobie; offset with focused helpers (`DbTx`, row mappers).
- Flyway-style SQL files under `backend/src/main/resources/db/migration/`; canonical `V001` lives in
  [db/V001__init.sql](../db/V001__init.sql) until the backend module exists.
- Domain *User* maps to table **`press_user`** (H2 reserved word safety).
