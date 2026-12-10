# API contract (MVP)

All paths are relative to the server root. JSON request and response bodies are defined in
[openapi/press-api.yaml](openapi/press-api.yaml).

## Authentication

- **HTTP Basic** (OpenAPI `basicAuth`) for authenticated routes, aligned with CommaFeed SmallRye OpenAPI defaults.
- **Optional** `X-Press-Api-Key: <uuid>` treated as equivalent to Basic for API clients (CommaFeed `apiKey` parity).
- **Initial setup** and **public** server info do not require auth.

CommaFeed also supports form login and cookies; PRESS MVP should document the chosen cookie name once implemented.

## NetNewsWire (Google Reader–compatible / FreshRSS account)

PRESS exposes a **FreshRSS-style Google Reader API** for NetNewsWire and similar clients. It uses the **same** user,
subscriptions, read state, and stars as the web UI, but a **separate Reader API password** (not the web login password). Under
Settings, use **Generate** or **Regenerate** to create a **system-generated** secret; the plaintext is shown **once** in the
response—copy it into NetNewsWire. You can **Clear** the password there as well.

- **Account type in NetNewsWire:** **FreshRSS** (self-hosted).
- **API URL:** `https://<host>/api/greader.php` (no path suffix in the app; NNW appends `/accounts/ClientLogin`, `/reader/api/0/…` itself). Use **HTTPS** when syncing from phones or over the internet; reverse proxies must forward `/api/greader.php` to the Press server.
- **Login in the app:** Use your Press **username** and the generated **Reader API password** you copied from Settings.
- **Folders:** Subscriptions without a web UI folder are exposed under the synthetic label **All** (`user/-/label/All`), matching how the web UI lists them under **All**.
- **ClientLogin body:** `SID`, `LSID=null`, and `Auth` (FreshRSS-style `username/<session-secret>` on the
  wire; the server still stores sessions with an internal separator). Use the **Auth** value in the `Authorization`
  header.
- **Reader routes** (after `ClientLogin`, with `Authorization: GoogleLogin auth=…`): include `user-info`, `tag/list`
  (starred, reading-list, Uncategorized, then user folders), `subscription/list` (normalizing feed-only or missing
  `<link>` values to the site origin root for `htmlUrl` so clients resolve favicons cleanly), `unread-count` (optional query
  `all=true` to include zero-count rows), `stream/items/ids`, `stream/items/contents` (including read/starred state
  tags in `categories`), `edit-tag` (supports multiple `i`, `a`, and `r` form fields in one transaction), `mark-all-as-read`
  (supports `s` stream ID and optional `ts` cutoff), subscription `quickadd` (URL may be in the **query** `quickadd=` as
  in NetNewsWire, or in the form body; stores the discovered feed title) / `edit` / `import`, `rename-tag`, `disable-tag`,
  and `token` for mutating requests (57-character FreshRSS-shaped action token). Mutating endpoints return `200 OK` with
  plain-text body `OK`.
- **Resource & item identifiers in Reader API:** Subscription stream IDs use `feed/<subscription-uuid>` (opaque per the Google Reader / FreshRSS specification). Article `itemRefs[].id` retains 64-bit integer `feed_entry_status.id` values and `stream/items/contents` formats item IDs as 16-digit zero-padded lowercase hex `tag:google.com,2005:reader/item/<hex16>` for full NetNewsWire and FreshRSS compatibility.
- **Stream order and `ot`:** `stream/items/ids` sorts and applies incremental `ot` (seconds, like Google Reader) using the same effective time as the web UI: `COALESCE(entry.published, entry.inserted_at)`. Item JSON still exposes feed `published`, and `crawlTimeMsec` / `timestampUsec` from first-seen `inserted_at`. Unread-count `newestItemTimestampUsec` per feed uses that same effective time for unread rows.

## Error representation

- Prefer **`application/json`** error body `{ "error": "message", "code": "optional_machine_code" }` with appropriate
  HTTP status.
- Where CommaFeed returns **plain text** errors, PRESS may still use JSON for consistency; document any exceptions in
  OpenAPI `description` fields.

## Endpoint catalog

### Server (`/rest/server`)

| Method | Path | Auth | Notes |
|--------|------|------|-------|
| GET | `/rest/server/get` | none | `ServerInfo`: version, flags, `initialSetupRequired`. |
| GET | `/rest/server/proxy` | user | `u` query: absolute image URL; returns bytes when `press.image-proxy-enabled` is true. **403** if disabled; **503** if fetch fails or response is not `image/*`. |
| GET | `/rest/ui/events` | token query | `text/event-stream` realtime updates. Requires `token` from `/rest/user/events/token`. |

### User (`/rest/user`)

| Method | Path | Auth | Notes |
|--------|------|------|-------|
| POST | `/rest/user/initialSetup` | none | 400 if users already exist. |
| POST | `/rest/user/register` | none | 400 if registrations disabled. |
| GET | `/rest/user/settings` | user | Includes optional `treeRootLabel` for the synthetic root folder display name. |
| POST | `/rest/user/settings` | user | Full replace or merge per OpenAPI. |
| POST | `/rest/user/events/token` | user | Mint short-lived token for `/rest/ui/events`. |
| GET | `/rest/user/profile` | user | Includes `apiKey`, `admin` flag. |
| POST | `/rest/user/profile` | user | Password change requires `currentPassword`. JSON body includes optional `readerApiPassword` plaintext only when `generateReaderApiPassword` was set in the request. |
| POST | `/rest/user/profile/deleteAccount` | user | **403** if user is the last admin, or if `press.demo-account-enabled` and username matches optional `press.demo-account-name`. |

Password reset endpoints are **optional** for MVP; include in OpenAPI only when `smtp` recovery is implemented.

### Admin (`/rest/admin`)

| Method | Path | Auth | Notes |
|--------|------|------|-------|
| POST | `/rest/admin/user/save` | admin | Create or update user. |
| GET | `/rest/admin/user/get/{id}` | admin | |
| GET | `/rest/admin/user/getAll` | admin | |
| POST | `/rest/admin/user/delete` | admin | Cannot delete self. |
| GET | `/rest/admin/metrics` | admin | Backward-compatible JSON (`users`, `feeds`, plus Scalarometer `metrics` map); optional `?format=json\|logfmt` and `?reset=true` (`Cache-Control: no-store`). |

### Category (`/rest/category`)

| Method | Path | Auth | Notes |
|--------|------|------|-------|
| GET | `/rest/category/get` | user | Root tree: synthetic `all` node; `name` defaults to **Press** and follows `treeRootLabel` in user settings when set. |
| GET | `/rest/category/entries` | user | `id`: category id, `all`, or `starred`. Query: `readType`, `newerThan`, `offset`,
  `limit` (cap 1000), `order`, `keywords`, `excludedSubscriptionIds`, `tag`. |
| GET | `/rest/category/entriesAsFeed` | user | RSS 2.0 XML. |
| POST | `/rest/category/mark` | user | `MarkRequest`; `id` may be `all` or `starred`. |
| POST | `/rest/category/add` | user | Returns new **UUID** id (JSON string). |
| POST | `/rest/category/delete` | user | `IdRequest`. |
| POST | `/rest/category/modify` | user | `CategoryModificationRequest`. |
| POST | `/rest/category/collapse` | user | `CollapseRequest`. |
| GET | `/rest/category/unreadCount` | user | List of `UnreadCount`. |

### Feed / subscription (`/rest/feed`)

| Method | Path | Auth | Notes |
|--------|------|------|-------|
| GET | `/rest/feed/entries` | user | Subscription UUID as query `id`. |
| GET | `/rest/feed/entriesAsFeed` | user | RSS XML. |
| POST | `/rest/feed/fetch` | user | `FeedInfoRequest` → `FeedInfo`. Normalizes scheme-less URLs to `https://`, supports feed auto-discovery from HTML `<link rel="alternate">` and bounded same-origin well-known fallback paths (`/feed`, `/rss`, `/rss.xml`, `/atom.xml`, `/feed.xml`, `/index.xml`) on HTML/empty/404/410 responses, and falls back to discovered page title or hostname when the feed `<title>` is empty. |
| POST | `/rest/feed/subscribe` | user | JSON body only; returns new subscription **UUID** (JSON string); **initial feed fetch is synchronous** before response. Uses the same URL normalization and feed auto-discovery as `/rest/feed/fetch`, persisting the canonical feed URL. |
| POST | `/rest/feed/unsubscribe` | user | `IdRequest`. |
| GET | `/rest/feed/get/{id}` | user | `Subscription`. |
| GET | `/rest/feed/favicon/{id}` | user | PNG icon (resolved via public favicon service from feed URL host). |
| POST | `/rest/feed/modify` | user | Name, category, position, optional **filter** (per `feed_subscription.filter`, V002), optional **url** (repoint subscription; synchronous fetch like subscribe). `pushNotificationsEnabled` / `autoMarkAsReadAfterDays` in OpenAPI are reserved and not persisted yet. |
| POST | `/rest/feed/mark` | user | `MarkRequest` with subscription id string. |
| GET | `/rest/feed/refresh` | user | Query `id` = subscription id; refresh that feed only. |
| GET | `/rest/feed/refreshAll` | user | 429 if cooldown (expose `forceRefreshCooldownDuration` in `ServerInfo`). |
| POST | `/rest/feed/import` | user | `multipart/form-data` field `file`. |
| GET | `/rest/feed/export` | user | OPML XML. |

### Entry (`/rest/entry`)

| Method | Path | Auth | Notes |
|--------|------|------|-------|
| GET | `/rest/entry/get` | user | Query `id`: entry status id (numeric) or synthetic `e-{entryId}-{subscriptionUuid}`; full `Entry` including content when available. |
| POST | `/rest/entry/mark` | user | `id` is **entry status id** or synthetic `e-{entryId}-{subscriptionUuid}` as string. |
| POST | `/rest/entry/markMultiple` | user | List of mark ops. |
| POST | `/rest/entry/star` | user | `StarRequest` needs `feedId` (subscription UUID). |
| GET | `/rest/entry/tags` | user | List of tag strings. |
| POST | `/rest/entry/tag` | user | `TagRequest`. |

## Behavioral notes

- **`POST /rest/feed/subscribe`**: performs **initial feed fetch synchronously** in the same request before returning (CommaFeed
  behavior) so the client can load entries immediately; on persistent fetch failure return an error and avoid committing an
  orphan subscription (see [ARCHITECTURE.md](ARCHITECTURE.md)).
- **`POST /rest/feed/modify`** with a new `url`: fetches like subscribe; if the subscription moves to a different `feed` row,
  **read/star state for that subscription is cleared** (`feed_entry_status` rows for that subscription). Returns **400** with
  `already subscribed` if the target feed is already subscribed under another subscription.
- **Paging**: `limit+1` fetch to set `hasMore`; trim before response (CommaFeed pattern).
- **`ignoredReadStatus`**: true when keywords, `starred` pseudo-category, or tag filter applies.
- **Timestamps**: use epoch millis for API fields named `newerThan`, `olderThan`, `insertedBefore` where CommaFeed does.
- **Demo account**: if enabled, restrict destructive ops (import) similar to CommaFeed.

## Versioning

- OpenAPI `info.version` tracks **API contract** version; server `ServerInfo.version` is **application release**.
