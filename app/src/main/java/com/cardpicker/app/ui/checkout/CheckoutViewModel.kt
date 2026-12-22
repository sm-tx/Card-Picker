package com.cardpicker.app.ui.checkout

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cardpicker.app.CardPickerApp
import com.cardpicker.app.ai.CardRecommendation
import com.cardpicker.app.ai.RecommendationResult
import com.cardpicker.app.location.LocationResult
import com.cardpicker.app.location.PlaceCandidate
import com.cardpicker.app.location.PlaceResolution
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface CheckoutUiState {
    data object Locating : CheckoutUiState
    data class PickingStore(
        val candidates: List<PlaceCandidate>,
        val canSearchWider: Boolean = true
    ) : CheckoutUiState
    data class EmptyStores(val searchedWider: Boolean) : CheckoutUiState
    data class Computing(
        val merchantName: String,
        val statusText: String = "Analyzing locally using your location..."
    ) : CheckoutUiState
    data class Result(
        val merchantName: String,
        val recommendation: CardRecommendation,
        val hasOtherNearbyStores: Boolean = false
    ) : CheckoutUiState
    data class Error(
        val message: String,
        val needsLocationPermission: Boolean = false
    ) : CheckoutUiState
}

class CheckoutViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as CardPickerApp
    private val aiEngine = app.recommendationEngine

    private val _uiState = MutableStateFlow<CheckoutUiState>(CheckoutUiState.Locating)
    val uiState: StateFlow<CheckoutUiState> = _uiState.asStateFlow()

    var triggerSource: String = "App / Tile"
    private var cachedNearbyCandidates: List<PlaceCandidate> = emptyList()
    private var currentRadiusMeters: Double = DEFAULT_RADIUS_METERS
    private var lastLatitude: Double = 0.0
    private var lastLongitude: Double = 0.0

    init {
        startCheckoutFlow()
    }

    fun startCheckoutFlow(radiusMeters: Double = DEFAULT_RADIUS_METERS) {
        currentRadiusMeters = radiusMeters
        viewModelScope.launch {
            _uiState.value = CheckoutUiState.Locating

            when (val loc = app.locationRepository.getCurrentCoordinates()) {
                is LocationResult.PermissionMissing -> {
                    _uiState.value = CheckoutUiState.Error(
                        message = "Location permission is needed to detect nearby stores.",
                        needsLocationPermission = true
                    )
                }
                is LocationResult.Error -> {
                    _uiState.value = CheckoutUiState.Error(message = loc.message)
                }
                is LocationResult.Success -> {
                    lastLatitude = loc.latitude
                    lastLongitude = loc.longitude

                    when (
                        val resolution = app.placesRepository.findNearbyMerchants(
                            latitude = loc.latitude,
                            longitude = loc.longitude,
                            radiusMeters = radiusMeters
                        )
                    ) {
                        is PlaceResolution.SingleMerchant -> {
                            cachedNearbyCandidates = resolution.allCandidates
                            evaluateMerchant(resolution.place)
                        }
                        is PlaceResolution.NeedsDisambiguation -> {
                            cachedNearbyCandidates = resolution.candidates
                            _uiState.value = CheckoutUiState.PickingStore(
                                candidates = resolution.candidates,
                                canSearchWider = radiusMeters < WIDER_RADIUS_METERS
                            )
                        }
                        is PlaceResolution.Empty -> {
                            cachedNearbyCandidates = emptyList()
                            _uiState.value = CheckoutUiState.EmptyStores(
                                searchedWider = radiusMeters >= WIDER_RADIUS_METERS
                            )
                        }
                        is PlaceResolution.Error -> {
                            _uiState.value = CheckoutUiState.Error(resolution.message)
                        }
                    }
                }
            }
        }
    }

    fun searchWider() {
        startCheckoutFlow(radiusMeters = WIDER_RADIUS_METERS)
    }

    fun showNearbyStores() {
        if (cachedNearbyCandidates.isNotEmpty()) {
            _uiState.value = CheckoutUiState.PickingStore(
                candidates = cachedNearbyCandidates,
                canSearchWider = currentRadiusMeters < WIDER_RADIUS_METERS
            )
        } else {
            startCheckoutFlow()
        }
    }

    fun onMerchantSelected(merchant: PlaceCandidate) {
        viewModelScope.launch {
            evaluateMerchant(merchant)
        }
    }

    private suspend fun evaluateMerchant(merchant: PlaceCandidate) {
        _uiState.value = CheckoutUiState.Computing(merchant.name)

        val ownedCards = app.cardRepository.getOwnedCardsSnapshot()
        if (ownedCards.isEmpty()) {
            _uiState.value = CheckoutUiState.Error(
                "No owned cards selected. Open CardPicker to enable your cards."
            )
            return
        }

        val compactJson = app.cardRepository.buildCompactOwnedCardsJson(ownedCards)
        when (val result = aiEngine.recommendCard(ownedCards, compactJson, merchant)) {
            is RecommendationResult.Success -> {
                app.cardRepository.recordInvocation(
                    triggerSource = triggerSource,
                    merchantName = merchant.name,
                    recommendedCard = result.recommendation.cardName,
                    reason = result.recommendation.reason
                )
                _uiState.value = CheckoutUiState.Result(
                    merchantName = merchant.name,
                    recommendation = result.recommendation,
                    hasOtherNearbyStores = cachedNearbyCandidates.size > 1
                )
            }
            is RecommendationResult.Error -> {
                _uiState.value = CheckoutUiState.Error(result.message)
            }
        }
    }

    companion object {
        private const val DEFAULT_RADIUS_METERS = 45.0
        private const val WIDER_RADIUS_METERS = 150.0
    }
}
