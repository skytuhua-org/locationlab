# Provider policy gate

Status: **NOT APPROVED / no live requests enabled** as of 2026-12-04 UTC. Launch B reviewed only public documentation. No owner authorization, provider account, billing approval, regional smoke test, credential, legal approval, or approved intended-use interpretation exists in this repository. The integrated app continues to select synthetic or unavailable routing only. Live `MapboxRoutingProvider` activation is blocked and must fail closed until explicit owner approval is recorded.

## Public evidence reviewed

- Mapbox Directions API documentation: <https://docs.mapbox.com/api/navigation/directions/> (fetched 2026-12-04 UTC)
- Mapbox Product Terms landing page: <https://www.mapbox.com/legal/product-terms> (fetched 2026-12-04 UTC)
- Mapbox Product Terms PDF, **October 20, 2026**: linked from the landing page as `Mapbox Product Terms (October 20, 2026).pdf` (fetched 2026-12-04 UTC)
- Mapbox pricing page: <https://www.mapbox.com/pricing> (fetched 2026-12-04 UTC)
- Mapbox Traffic Data page: <https://www.mapbox.com/traffic-data> (fetched 2026-12-04 UTC)

The public Directions documentation describes up to 25 coordinates for `mapbox/driving-traffic`, GeoJSON geometry, and per-edge `distance`, `duration`, `speed`, `congestion`, beta `maxspeed`, and closure/incident annotations. The offline DTO and fixtures were shaped from that public schema. This is schema compatibility evidence only; it is **not** evidence that using returned road data to derive simulated device locations is permitted.

## Authorization decision table

| Required decision | Status | Evidence / gap |
|---|---|---|
| Provider and product | **Candidate only: Mapbox Directions API, `mapbox/driving-traffic` profile** | No provider selected or approved by owner. `mapbox/driving` remains the only documented fallback outside traffic coverage. |
| Terms URL and effective terms date | **Public copy identified; not accepted** | Product Terms landing page plus PDF labeled October 20, 2026, fetched 2026-12-04 UTC. Owner/counsel has not accepted this copy or its applicability to the intended use. |
| Reviewed clauses | **Blocking concerns identified; no legal approval** | §1.4 requires Mapbox/OpenStreetMap attribution and, when displaying a Mapbox map, an “Improve this map” link. §1.5 prohibits derived works/reverse engineering and certain competitive or AI uses. §1.6 prohibits tracing, deriving or extracting content/data/information except narrow satellite/OSM cases. §1.9 defaults to human-initiated queries only, no bulk/automated queries, and no export/download/cache/storage of service results. §2.10.1 specifically prohibits export, download, cache or storage of Navigation API results. §2.12 separately restricts Traffic Data and Movement Data. These clauses may prohibit both recurring automated refreshes and deriving simulated device locations from route results absent express permission. |
| Intended routing-derived simulated-location use | **NOT APPROVED** | No explicit written permission exists for deriving simulation geometry, speed, duration, congestion or provenance state from Directions API results. Because §§1.6, 1.9 and 2.10.1 are directly relevant, do not infer permission from API access or schema documentation. |
| Display, basemap and attribution obligations | **INCOMPLETE / NOT APPROVED** | §1.4 attribution requirements are documented, but no approved rendering design, basemap compatibility decision, placement, logo asset, supplier-notice handling, or “Improve this map” integration exists. Traffic Data marketing says Traffic Data may be used with any map or without a map, but that statement concerns the separate data product and does not override Navigation API restrictions. |
| Refresh and rate limits | **Technical limits documented; intended automated use NOT APPROVED** | Directions documentation states maximum 300 requests/minute, 25 coordinates per driving/driving-traffic request, one multi-coordinate request counted as one request, and maximum total waypoint distance 10,000 km. Traffic coverage is limited to supported geographies and `driving-traffic` falls back to `driving` outside coverage. The planned 120-second refresh is below the technical rate limit but may still violate the §1.9 restriction on bulk/automated queries without express permission. |
| Retention and export of route data | **NOT APPROVED / prohibited by default** | `exportAuthorized` and `persistentStorageAuthorized` remain false. §1.9 and §2.10.1 prohibit export, download, cache or storage of Navigation API results unless expressly permitted. Only transient in-memory processing can even be proposed, and only after written approval; raw responses must never be committed or logged. |
| Token placement and restrictions | **NOT CONFIGURED / NO CREDENTIAL EXISTS** | No token is in source, tests, fixtures, logs, screenshots or CI. If approved later, use a scoped secret supplied locally or through protected CI only for authorized smoke validation; never print the token or forward it across redirects. The adapter already restricts the token to `https://api.mapbox.com` and approved driving profiles. |
| Geographic coverage | **NOT VALIDATED** | Documentation says traffic coverage is limited to supported geographies and unsupported areas fall back to `driving`. No live regional coverage or real-route smoke test has been authorized or performed. |
| Pricing and billing | **Public pricing recorded; NOT APPROVED** | Pricing page states Directions API includes up to 100,000 free monthly requests, then $2.00 per 1,000 for 100,001-500,000, $1.60 per 1,000 for 500,001-1,000,000, $1.20 per 1,000 for 1,000,001-5,000,000, then sales pricing. No account, billing owner, budget cap or purchase approval exists. |
| Permitted alternative | **Synthetic/unavailable routing remains the only permitted mode** | Continue using invented fixtures and explicit synthetic provenance for development and CI. A live alternative requires either written Mapbox permission covering this exact use or another provider/order expressly licensing routing-derived simulation, automated refresh, required retention, attribution and regional use. |
| Approval owner and date | **NONE** | Maintainer/owner has not supplied written provider, legal, billing, credential, attribution, retention or regional-smoke approval. |

## Interface and provenance coordination

The merged app/model interface already distinguishes `unavailable`, `synthetic`, `estimated(retrievedAt:)`, `stale` and `modeled`. Launch B treats those as the current coordination contract and does not request a shared-contract change. Traffic returned by a routing provider is an estimate, never a measured observation; provider output must not be labeled as live observed traffic. Exact local GPX replay never uses a route provider.

## Implementation constraints until approval

1. No live routing request is permitted in CI or tests. Tests use invented synthetic JSON and a fake HTTP client only.
2. `RouteContentPolicy.simulationAuthorized` must be explicit. A synthetic test policy never authorizes real provider content.
3. Real provider content remains deny-by-default. It must not be exported to GPX, stored persistently, published as a fixture, or displayed without the required attribution and compatible basemap/UI review.
4. Strict local GPX replay must not upload private GPX data to a routing provider.
5. The optional `MapboxRoutingProvider` adapter is present only so the transport boundary can be tested offline. Production composition must use unavailable/synthetic routing unless explicit owner authorization is supplied.
6. Any reported closure or incident marked closed is rejected until the frozen route model can represent it; the adapter must not silently erase closure evidence. Open incidents are not represented in the v1 route model and must never be presented as observed traffic.
7. If authorization is later supplied, perform one bounded, owner-approved regional smoke test, record only redacted status/policy evidence, and keep raw provider responses and credentials out of the repository.
