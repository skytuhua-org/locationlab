# Provider policy gate

Status: **NOT APPROVED / no live requests enabled** as of 2026-12-03. Agent 02 reviewed only public documentation. No owner authorization, provider account, billing approval, regional smoke test, credential, or legal review exists in this repository. The integrated app selects an explicitly synthetic PreviewRoutingProvider. Live MapboxRoutingProvider activation is blocked; any real routing composition must fail closed until approval.

## Public schema evidence reviewed

- Mapbox Directions API documentation: <https://docs.mapbox.com/api/navigation/directions/> (fetched 2026-12-03)
- Mapbox product terms landing page: <https://www.mapbox.com/legal/product-terms> (fetched 2026-12-03; no permission inferred)

The public Directions documentation describes up to 25 coordinates for `mapbox/driving-traffic`, GeoJSON geometry, and per-edge `distance`, `duration`, `speed`, `congestion`, beta `maxspeed`, and closure annotations. The offline DTO and fixtures were shaped from that public schema. This is schema compatibility evidence only; it is **not** evidence that using returned road data to derive simulated device locations is permitted.

## Authorization decision table

| Required decision | Status | Evidence / gap |
|---|---|---|
| Provider | Mapbox Directions candidate only | No provider selected or approved by owner |
| Terms URL | Candidate URL recorded above | Complete current terms review and counsel/owner acceptance missing |
| Effective terms date | UNKNOWN | Not recorded from an authoritative copy accepted by owner |
| Reviewed clauses | INCOMPLETE | Public landing page/schema pages fetched; no clause-level approval |
| Display and attribution obligations | UNKNOWN | Requires approved rendering/integration design from Agent 04 and terms review |
| Routing-derived simulated-location use | NOT APPROVED | No explicit permission for this intended use |
| Refresh/rate limits | UNKNOWN FOR THIS USE | API coordinate limit documented; account/application rate approval missing |
| Retention/export of route data | NOT APPROVED | `exportAuthorized` and `persistentStorageAuthorized` default false |
| Token placement and restrictions | NOT CONFIGURED | No token in repository, environment lookup, tests, or CI |
| Geographic coverage | NOT VALIDATED | No live regional coverage or smoke test performed |
| Pricing/billing | NOT APPROVED | No account or billing authorization |
| Approval owner and date | NONE | Maintainer/owner has not supplied written approval |

## Launch phase

[Issue #11](https://github.com/skytuhua-org/locationlab/issues/11) and [Launch B](launch/02-routing.md) own the remaining provider qualification. The current adapter, closure validation and synthetic tests are merged; authorization, live requests, billing, regional coverage and legal review remain blocked.

## Implementation constraints until approval

1. No live routing request is permitted in CI or tests. Tests use invented synthetic JSON and a fake HTTP client only.
2. `RouteContentPolicy.simulationAuthorized` must be explicit. A synthetic test policy never authorizes real provider content.
3. Real provider content remains deny-by-default. It must not be exported to GPX, stored persistently, published as a fixture, or displayed without the required attribution and compatible basemap/UI review.
4. Strict local GPX replay must not upload private GPX data to a routing provider.
5. The optional `MapboxRoutingProvider` adapter is present only so the transport boundary can be tested offline. The current PreviewRoutingProvider remains synthetic; any real routing composition must use UnavailableRoutingProvider or equivalent deny-by-default behavior until approval exists.
6. If authorization is later supplied, perform one redacted regional smoke test, record exact status and policy constraints, and keep raw provider responses and credentials out of the repository.
