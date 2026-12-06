package org.locationlab.androidemulator.routing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import java.util.Locale

class NominatimSearchProvider(
    private val policy: ProviderPolicy,
    private val httpClient: OkHttpClient = BoundedHttpClient.defaultClient(policy),
) : PlaceSearchProvider {

    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    override suspend fun search(request: PlaceSearchRequest): RoutingResult<List<PlaceResult>> {
        if (!request.explicitSubmit) {
            return RoutingResult.Failure(
                RoutingError.ProviderPolicyViolation(
                    "Place search requires explicit submit; unapproved live autocomplete requests are blocked",
                ),
            )
        }

        val baseUrl = when (val validated = policy.validateSearchEndpoint()) {
            is RoutingResult.Success -> validated.value
            is RoutingResult.Failure -> return validated
        }

        val boundedLimit = minOf(request.limit, policy.maxSearchResults)
        val url = buildSearchUrl(baseUrl, request, boundedLimit)
        val httpRequest = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", policy.userAgent)
            .get()
            .build()

        val response = when (val httpResult = BoundedHttpClient.execute(httpClient, httpRequest, policy)) {
            is RoutingResult.Success -> httpResult.value
            is RoutingResult.Failure -> return httpResult
        }

        if (response.statusCode !in 200..299) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse(
                    reason = "Nominatim endpoint returned HTTP ${response.statusCode}",
                    httpStatus = response.statusCode,
                ),
            )
        }

        return parseResults(response.bodyText, boundedLimit)
    }

    internal fun buildSearchUrl(baseUrl: HttpUrl, request: PlaceSearchRequest, boundedLimit: Int): HttpUrl {
        val builder = baseUrl.newBuilder()
            .addPathSegment("search")
            .addQueryParameter("q", request.query.trim())
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("addressdetails", "1")
            .addQueryParameter("limit", boundedLimit.toString())

        request.near?.let { near ->
            val delta = VIEWBOX_HALF_SPAN_DEGREES
            val left = (near.longitudeDegrees - delta).coerceIn(-180.0, 180.0)
            val right = (near.longitudeDegrees + delta).coerceIn(-180.0, 180.0)
            val top = (near.latitudeDegrees + delta).coerceIn(-90.0, 90.0)
            val bottom = (near.latitudeDegrees - delta).coerceIn(-90.0, 90.0)
            builder.addQueryParameter(
                "viewbox",
                String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", left, top, right, bottom),
            )
        }

        return builder.build()
    }

    private fun parseResults(rawJson: String, boundedLimit: Int): RoutingResult<List<PlaceResult>> {
        val dtos = try {
            strictJson.decodeFromString<List<NominatimPlaceDto>>(rawJson)
        } catch (e: SerializationException) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Malformed Nominatim JSON: ${e.message}"),
            )
        } catch (e: IllegalArgumentException) {
            return RoutingResult.Failure(
                RoutingError.InvalidResponse("Invalid Nominatim payload: ${e.message}"),
            )
        }

        val results = ArrayList<PlaceResult>(minOf(dtos.size, boundedLimit))
        for (dto in dtos.take(boundedLimit)) {
            val lat = dto.lat?.toDoubleOrNull()
            val lon = dto.lon?.toDoubleOrNull()
            if (lat == null || lon == null) {
                return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Nominatim result has missing or non-numeric lat/lon"),
                )
            }
            val coordinate = GeoCoordinate.orNull(
                latitudeDegrees = lat,
                longitudeDegrees = lon,
                provenance = CoordinateProvenance.SEARCH_RESULT,
            ) ?: return RoutingResult.Failure(
                RoutingError.InvalidResponse("Nominatim result has out-of-bounds coordinate (lat=$lat, lon=$lon)"),
            )

            val displayName = dto.displayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: return RoutingResult.Failure(
                    RoutingError.InvalidResponse("Nominatim result missing display_name"),
                )
            val primaryName = dto.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: displayName.substringBefore(',').trim().ifEmpty { displayName }

            results.add(
                PlaceResult(
                    name = primaryName,
                    displayName = displayName,
                    coordinate = coordinate,
                    address = displayName,
                    category = dto.category ?: dto.type,
                    placeId = dto.placeId?.toString(),
                    attribution = policy.searchAttribution,
                ),
            )
        }
        return RoutingResult.Success(results)
    }

    companion object {
        private const val VIEWBOX_HALF_SPAN_DEGREES = 0.25
    }
}

@Serializable
internal data class NominatimPlaceDto(
    @SerialName("place_id")
    val placeId: Long? = null,
    val lat: String? = null,
    val lon: String? = null,
    val name: String? = null,
    @SerialName("display_name")
    val displayName: String? = null,
    val category: String? = null,
    val type: String? = null,
)
