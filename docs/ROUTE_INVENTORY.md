# Route inventory (generated reference)

This file compares **implemented** HTTP routes with **`docs/openapi/press-api.yaml`** paths. Regenerate when adding routes.

## REST (`PressRoutes`)

| Method | Path pattern | Notes |
|--------|----------------|-------|
| GET | `/rest/ui/events` | SSE; `token` query |
| GET | `/rest/server/get` | Public |
| POST | `/rest/user/initialSetup` | Public |
| POST | `/rest/user/register` | Public |
| GET | `/rest/server/proxy` | Auth; `u` query (image proxy) |
| POST | `/rest/user/events/token` | Auth |
| GET/POST | `/rest/user/profile` | Auth |
| POST | `/rest/user/profile/deleteAccount` | Auth |
| GET/POST | `/rest/user/settings` | Auth; password-change gate |
| GET | `/rest/category/get` | Auth |
| GET | `/rest/category/entries` | Auth |
| GET | `/rest/category/entriesAsFeed` | Auth |
| GET | `/rest/category/unreadCount` | Auth |
| POST | `/rest/category/mark` | Auth |
| POST | `/rest/category/add` | Auth |
| POST | `/rest/category/delete` | Auth |
| POST | `/rest/category/modify` | Auth |
| POST | `/rest/category/collapse` | Auth |
| POST | `/rest/feed/fetch` | Auth |
| POST | `/rest/feed/subscribe` | Auth |
| POST | `/rest/feed/unsubscribe` | Auth |
| GET | `/rest/feed/entries` | Auth |
| GET | `/rest/feed/entriesAsFeed` | Auth |
| GET | `/rest/feed/refreshAll` | Auth |
| GET | `/rest/feed/refresh` | Auth; `id` query |
| GET | `/rest/feed/export` | Auth |
| POST | `/rest/feed/import` | Auth |
| GET | `/rest/feed/get/{id}` | Auth |
| GET | `/rest/feed/favicon/{id}` | Auth |
| POST | `/rest/feed/modify` | Auth |
| POST | `/rest/feed/mark` | Auth |
| GET | `/rest/entry/get` | Auth |
| POST | `/rest/entry/mark` | Auth |
| POST | `/rest/entry/markMultiple` | Auth |
| POST | `/rest/entry/star` | Auth |
| GET | `/rest/entry/tags` | Auth |
| POST | `/rest/entry/tag` | Auth |
| POST | `/rest/admin/user/save` | Admin |
| GET | `/rest/admin/user/get/{id}` | Admin |
| GET | `/rest/admin/user/getAll` | Admin |
| POST | `/rest/admin/user/delete` | Admin |
| GET | `/rest/admin/metrics` | Admin |

## Google Reader API (`GReaderRoutes`)

Base: `/api/greader.php`

| Method | Path pattern |
|--------|----------------|
| GET/POST | `/api/greader.php/accounts/ClientLogin` |
| GET | `/api/greader.php/reader/api/0/token` |
| GET | `/api/greader.php/reader/api/0/user-info` |
| GET | `/api/greader.php/reader/api/0/tag/list` |
| GET | `/api/greader.php/reader/api/0/subscription/list` |
| GET | `/api/greader.php/reader/api/0/unread-count` |
| GET | `/api/greader.php/reader/api/0/stream/items/ids` |
| POST | `/api/greader.php/reader/api/0/stream/items/contents` |
| POST | `/api/greader.php/reader/api/0/edit-tag` |
| POST | `/api/greader.php/reader/api/0/subscription/quickadd` |
| POST | `/api/greader.php/reader/api/0/subscription/edit` |
| POST | `/api/greader.php/reader/api/0/subscription/import` |
| POST | `/api/greader.php/reader/api/0/rename-tag` |
| POST | `/api/greader.php/reader/api/0/disable-tag` |

## OpenAPI parity

- **Not in contract**: Google Reader paths (documented in [`API_CONTRACT.md`](API_CONTRACT.md) and [`README.md`](../README.md)).
- **Legacy subscribe GET**: not implemented; removed from OpenAPI (CommaFeed-style redirect was optional).
