package org.locationlab.androidemulator.routing

interface PlaceSearchProvider {
    suspend fun search(request: PlaceSearchRequest): RoutingResult<List<PlaceResult>>
}
