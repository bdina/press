# Documentation vs implementation gap register

Normative order: [`openapi/press-api.yaml`](openapi/press-api.yaml) → [`API_CONTRACT.md`](API_CONTRACT.md) → data model / migrations → narrative docs.

| ID | Surface | Resolution | Notes |
|----|---------|------------|-------|
| G-01 | `docs/README.md` “not yet scaffolded” | **amend-spec** | Replaced with current layout; repo is scaffolded. |
| G-02 | Root `README.md` MVP bullets incomplete | **amend-spec** | Updated to reflect shipped backend + frontend + GReader. |
| G-03 | `ARCHITECTURE.md` split `routes/*.scala` | **amend-spec** | Documented `api/PressRoutes` + `api/GReaderRoutes` as the actual structure. |
| G-04 | `GET /rest/feed/refresh` missing from OpenAPI | **implement** | Path added to OpenAPI; implemented in code already. |
| G-05 | `GET /rest/server/proxy` not implemented | **implement** | `ImageProxyService` + `ImageHttpFetch`; gated by `press.image-proxy-enabled`. |
| G-06 | `GET /rest/feed/favicon/{id}` not implemented | **implement** | `FeedService.faviconPng` via Google favicons helper (matches UI approach). |
| G-07 | `POST /rest/user/profile/deleteAccount` not implemented | **implement** | `UserProfileService.deleteOwnAccount`; blocks last admin and optional demo user name. |
| G-08 | `GET /rest/feed/subscribe` in OpenAPI, not in server | **amend-spec** | Legacy CommaFeed redirect not implemented; removed from OpenAPI. |
| G-09 | `API_CONTRACT.md` catalog / filter note | **amend-spec** | Tables synced; feed modify documents filter (V002). |
| G-10 | `docs/db` vs backend migrations | **amend-spec** | Policy: `docs/db` mirrors all versioned SQL; see [`MIGRATIONS.md`](MIGRATIONS.md). |
| G-11 | Google Reader API paths not in OpenAPI | **defer** | Documented in [`API_CONTRACT.md`](API_CONTRACT.md); optional future OpenAPI extension. |

**Owner sign-off:** Maintainer review on next release; update this table when adding routes or deferring scope.

**Optional config:** `press.demo-account-name` — when set and `press.demo-account-enabled` is true, that user cannot self-delete (`POST /rest/user/profile/deleteAccount`).
