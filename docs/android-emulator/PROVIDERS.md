# LocationLab Android Emulator — Providers & Offline Policy

## Routing & Place Search (`:routing`)

| Provider | Role | Default Endpoint / Mode | Policy Guardrails |
|---|---|---|---|
| **OfflineFixtureRoutingProvider** | Default for CI, tests, and offline runs | In-memory fixtures (+ optional deterministic grid fallback) | Zero network I/O; never requires external credentials. |
| **OsrmRoutingProvider** | Road/cycle/foot routing | Configurable OSRM HTTP endpoint | `ProviderPolicy` enforces explicit opt-in, request rate limits, timeouts, response size caps, and `RouteNormalizer` coordinate/snap validation (`lon/lat` -> WGS84 `lat/lon`). |
| **NominatimSearchProvider** | Place search | Configurable Nominatim endpoint | Requires `explicitSubmit = true` (no keystroke autocomplete), enforces `User-Agent` and `>= 1s` rate limiting, and preserves attribution metadata. |

## Map Rendering (`:controller-app`)

- **Primary**: MapLibre Android SDK (`org.maplibre.gl:android-sdk`) configured with explicit attribution display.
- **Offline Fallback**: Interactive Compose Canvas map renderer used automatically when offline or when a tile style is unavailable, supporting tap-to-pick coordinates, route polylines, and current position/heading markers with zero network dependency.

## Privacy & Security Rules

- **No private GPX upload**: GPX files are parsed and replayed strictly locally on the host (`GpxLibraryRepository` + `BoundedGpxParser`). Only connector endpoints (optional To Start / Return / Drive Back anchors) are sent to a configured routing provider when online routing is enabled.
- **No credentials in repo**: No API keys, OAuth tokens, emulator gRPC tokens, or real provider responses are stored in source control or CI artifacts.
- **Loopback-only control**: Both `ControlServer` and `EmulatorAuthentication` enforce loopback (`127.0.0.1` / `::1`) bindings and redact bearer tokens/JWTs from logs.
