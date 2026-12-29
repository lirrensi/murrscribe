# Remote model index (`catalog.json`)

The model catalog can be updated **without shipping an app update**: commit
an updated `catalog.json` at the repo root, push to GitHub, and the app's
Setup screen ("Update index" button, plus a silent fetch every time Setup
opens) downloads it from the raw GitHub URL, validates every entry, caches
it, and rebuilds the pack list in place.

## Pieces

| What | Where |
| --- | --- |
| Bundled fallback catalog (source of truth in-repo) | `core/.../DefaultCatalog.kt` |
| Published index (generated) | `catalog.json` (repo root) |
| Generator | `scripts/gen_catalog_index.py` |
| Fetcher/parser/cache in app | `app/.../setup/RemoteCatalog.kt` (`INDEX_URL` const) |
| Live catalog holder | `AppGraph.catalogPacks` (cached remote → bundled) |

## Update workflow

1. Edit `DefaultCatalog.kt` (add/change packs; keep sections ordered —
   catalog order is the Setup UI order).
2. Run `python scripts/gen_catalog_index.py` (rewrites `catalog.json`,
   asserts 64-hex SHAs, positive sizes, https URLs).
3. Commit `catalog.json` (+ the Kotlin change) and push.
4. Phones pick it up: Setup → fetch on open, or tap **Update index**.
   The status line reports the result; failures (offline, 404, malformed)
   leave the cached/bundled index untouched — an invalid index is rejected
   wholesale, never applied partially.

## Notes

- **One-time URL fix on publish:** `RemoteCatalog.INDEX_URL` currently
  points at `raw.githubusercontent.com/murrscribe/murrscribe/main/catalog.json`
  as a placeholder (owner/repo `murrscribe/murrscribe`). When the GitHub
  repo is created, set the const to the real owner/repo — until then every
  fetch 404s and the app silently uses the bundled catalog, by design.
- Format: `{"indexVersion":1,"packs":[{id, engineId, family, displayName,
  languages[], section, minRamMb, license, files[{name, sizeBytes, sha256,
  url, gunzip}]}]}`. `sha256` may be empty only if size-only verification
  is acceptable for that file (tokens are always hashed in our index).
- Downloads still verify size + SHA-256 per file in `PackInstaller`
  before a pack counts as installed — the index being remote changes
  nothing about install safety.
