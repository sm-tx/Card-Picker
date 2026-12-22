package com.cardpicker.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

sealed interface LocationResult {
    data class Success(val latitude: Double, val longitude: Double) : LocationResult
    data object PermissionMissing : LocationResult
    data class Error(val message: String) : LocationResult
}

class LocationRepository(private val context: Context) {

    private val fusedClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentCoordinates(): LocationResult {
        if (!hasLocationPermission()) {
            return LocationResult.PermissionMissing
        }

        val cts = CancellationTokenSource()
        return try {
            // Fast path: reuse a fresh, accurate cached fix instead of waiting for a new GPS lock.
            val cached: Location? = runCatching { fusedClient.lastLocation.await() }.getOrNull()
            val cachedAgeMs = cached?.let {
                (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000L
            }
            if (cached != null && cachedAgeMs != null &&
                cachedAgeMs <= FRESH_FIX_MAX_AGE_MS &&
                cached.hasAccuracy() && cached.accuracy <= FRESH_FIX_MAX_ACCURACY_M
            ) {
                return LocationResult.Success(cached.latitude, cached.longitude)
            }

            val location: Location? = withTimeoutOrNull(CURRENT_FIX_TIMEOUT_MS) {
                fusedClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token).await()
            } ?: cached

            if (location != null) {
                LocationResult.Success(location.latitude, location.longitude)
            } else {
                LocationResult.Error("Unable to determine current GPS location.")
            }
        } catch (e: Exception) {
            LocationResult.Error(e.localizedMessage ?: "Location lookup failed")
        } finally {
            cts.cancel()
        }
    }

    companion object {
        private const val FRESH_FIX_MAX_AGE_MS = 60_000L
        private const val FRESH_FIX_MAX_ACCURACY_M = 50f
        private const val CURRENT_FIX_TIMEOUT_MS = 5_000L
    }
}
