package com.cardpicker.app.location

import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import com.cardpicker.app.data.local.PreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class PlaceCandidate(
    val id: String,
    val name: String,
    val primaryType: String?,
    val types: List<String>,
    val vicinity: String,
    val distanceMeters: Int
)

sealed interface PlaceResolution {
    data class SingleMerchant(
        val place: PlaceCandidate,
        val allCandidates: List<PlaceCandidate> = listOf(place)
    ) : PlaceResolution
    data class NeedsDisambiguation(val candidates: List<PlaceCandidate>) : PlaceResolution
    data object Empty : PlaceResolution
    data class Error(val message: String) : PlaceResolution
}

@Serializable
private data class NearbySearchRequest(
    val maxResultCount: Int = 10,
    val rankPreference: String = "DISTANCE",
    val locationRestriction: LocationRestriction
)

@Serializable
private data class LocationRestriction(
    val circle: Circle
)

@Serializable
private data class Circle(
    val center: LatLngDto,
    val radius: Double
)

@Serializable
private data class LatLngDto(
    val latitude: Double,
    val longitude: Double
)

@Serializable
private data class NearbySearchResponse(
    val places: List<PlaceDto> = emptyList()
)

@Serializable
private data class PlaceDto(
    val id: String = "",
    val displayName: DisplayNameDto? = null,
    val primaryType: String? = null,
    val types: List<String> = emptyList(),
    val shortFormattedAddress: String? = null,
    val location: LatLngDto? = null
)

@Serializable
private data class DisplayNameDto(
    val text: String = ""
)

class PlacesRepository(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val signingSha1: String? by lazy { computeAppSigningSha1(context) }

    suspend fun findNearbyMerchants(
        latitude: Double,
        longitude: Double,
        radiusMeters: Double = 45.0
    ): PlaceResolution = withContext(Dispatchers.IO) {
        val apiKey = preferencesRepository.getPreferences().placesApiKey
        if (apiKey.isBlank()) {
            return@withContext PlaceResolution.Error(
                "Google Places API key is not configured. Add it in Settings or local.properties."
            )
        }

        val payload = NearbySearchRequest(
            maxResultCount = 10,
            rankPreference = "DISTANCE",
            locationRestriction = LocationRestriction(
                circle = Circle(
                    center = LatLngDto(latitude, longitude),
                    radius = radiusMeters
                )
            )
        )

        val requestBuilder = Request.Builder()
            .url("https://places.googleapis.com/v1/places:searchNearby")
            .header("Content-Type", "application/json")
            .header("X-Goog-Api-Key", apiKey)
            .header("X-Android-Package", context.packageName)
            .header(
                "X-Goog-FieldMask",
                "places.id,places.displayName,places.primaryType,places.types,places.shortFormattedAddress,places.location"
            )
            .post(json.encodeToString(payload).toRequestBody("application/json".toMediaType()))

        signingSha1?.let { sha1 ->
            requestBuilder.header("X-Android-Cert", sha1)
        }
        val request = requestBuilder.build()

        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext PlaceResolution.Error(
                        "Places API error (${response.code}): ${response.message}"
                    )
                }
                val body = response.body?.string()
                    ?: return@withContext PlaceResolution.Empty
                val parsed = json.decodeFromString<NearbySearchResponse>(body)
                val candidates = parsed.places.mapNotNull { dto ->
                    val name = dto.displayName?.text?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val distance = dto.location?.let { loc ->
                        val results = FloatArray(1)
                        Location.distanceBetween(
                            latitude,
                            longitude,
                            loc.latitude,
                            loc.longitude,
                            results
                        )
                        results[0].roundToInt()
                    } ?: 0
                    PlaceCandidate(
                        id = dto.id,
                        name = name,
                        primaryType = dto.primaryType,
                        types = dto.types,
                        vicinity = dto.shortFormattedAddress ?: "",
                        distanceMeters = distance
                    )
                }.sortedBy { it.distanceMeters }

                disambiguatePlaces(candidates)
            }
        } catch (e: Exception) {
            PlaceResolution.Error(e.localizedMessage ?: "Nearby search failed")
        }
    }

    companion object {
        private val RETAIL_DINING_TYPES = setOf(
            "restaurant", "cafe", "coffee_shop", "bakery", "bar", "fast_food_restaurant",
            "meal_takeaway", "store", "clothing_store", "department_store", "supermarket",
            "grocery_store", "electronics_store", "shoe_store", "sporting_goods_store",
            "book_store", "home_goods_store", "pharmacy", "convenience_store", "gas_station"
        )

        /**
         * Disambiguation rules:
         * - Empty -> Empty
         * - Contains shopping_mall OR > 2 closely spaced retail/dining venues -> NeedsDisambiguation (top 8)
         * - Otherwise -> SingleMerchant(first candidate)
         */
        fun disambiguatePlaces(candidates: List<PlaceCandidate>): PlaceResolution {
            if (candidates.isEmpty()) return PlaceResolution.Empty

            val hasMall = candidates.any {
                it.primaryType == "shopping_mall" || "shopping_mall" in it.types
            }
            val retailDiningCount = candidates.count { candidate ->
                candidate.primaryType in RETAIL_DINING_TYPES ||
                    candidate.types.any { it in RETAIL_DINING_TYPES }
            }

            if (hasMall || retailDiningCount > 2) {
                val filtered = candidates
                    .filterNot { it.primaryType == "shopping_mall" && candidates.size > 1 }
                    .take(8)
                return PlaceResolution.NeedsDisambiguation(filtered.ifEmpty { candidates.take(8) })
            }

            return PlaceResolution.SingleMerchant(
                place = candidates.first(),
                allCandidates = candidates.take(8)
            )
        }

        @Suppress("DEPRECATION")
        private fun computeAppSigningSha1(context: Context): String? {
            return runCatching {
                val pm = context.packageManager
                val signatureBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val info = pm.getPackageInfo(
                        context.packageName,
                        PackageManager.GET_SIGNING_CERTIFICATES
                    )
                    info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
                } else {
                    val info = pm.getPackageInfo(
                        context.packageName,
                        PackageManager.GET_SIGNATURES
                    )
                    info.signatures?.firstOrNull()?.toByteArray()
                } ?: return@runCatching null

                val digest = MessageDigest.getInstance("SHA-1").digest(signatureBytes)
                digest.joinToString("") { "%02X".format(it) }
            }.getOrNull()
        }
    }
}
