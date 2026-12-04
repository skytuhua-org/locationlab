# Provider policy gate

Status: NOT APPROVED / no live requests enabled. Agent 02 owns evaluation. Use synthetic response fixtures in CI and UI previews. Do not obtain or expose a token until the intended use has been authorized. Record provider, terms URL, effective date, reviewed clauses, display and attribution obligations, routing-derived simulation permission, refresh and rate limits, permitted retention/export, token placement, geographic coverage, approval owner and date. Keep a reference to the authorization, not a private contract or secret in this public repository.

- Mapbox Directions: https://docs.mapbox.com/api/navigation/directions/ ; https://www.mapbox.com/legal/product-terms
- Google Routes: https://developers.google.com/maps/documentation/routes/policies
- TomTom Routing: https://docs.tomtom.com/routing-api/documentation/tomtom-maps/v1/calculate-route

No approval means `UnavailableRoutingProvider` remains the production default. A route obtained under a restricted license must not be exported to GPX, stored persistently, published in a fixture, or displayed on a disallowed basemap. Strict local GPX replay must not upload the file to any provider.
