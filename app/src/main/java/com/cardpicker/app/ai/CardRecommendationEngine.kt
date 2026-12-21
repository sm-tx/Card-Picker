package com.cardpicker.app.ai

import com.cardpicker.app.data.model.CardWithUserState
import com.cardpicker.app.location.PlaceCandidate
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateTypedContentRequest
import com.google.mlkit.genai.schema.annotations.Generable
import com.google.mlkit.genai.schema.annotations.Guide
import kotlinx.coroutines.flow.collect

@Generable("Credit card recommendation for checkout")
data class CardRecommendation(
    @Guide(description = "Exact card name from the user's owned cards")
    var cardName: String = "",
    @Guide(description = "Concise reason under 12 words citing the multiplier or active credit")
    var reason: String = "",
    @Guide(description = "Number of swipes needed: wallet_position minus 1")
    var swipeCount: Int = 0
)

sealed interface ModelReadiness {
    data object Ready : ModelReadiness
    data class Error(val message: String) : ModelReadiness
}

sealed interface RecommendationResult {
    data class Success(
        val recommendation: CardRecommendation,
        val matchedCard: CardWithUserState?
    ) : RecommendationResult

    data class Error(val message: String) : RecommendationResult
}

class CardRecommendationEngine {

    private var generativeModel: GenerativeModel? = null

    private fun getOrCreateModel(): GenerativeModel {
        return generativeModel ?: Generation.getClient().also { generativeModel = it }
    }

    suspend fun ensureModelReady(
        onDownloadProgress: (String) -> Unit = {}
    ): ModelReadiness {
        val model = getOrCreateModel()
        return try {
            when (val status = model.checkStatus()) {
                FeatureStatus.AVAILABLE -> ModelReadiness.Ready
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    onDownloadProgress("Downloading Gemini Nano on-device model...")
                    model.download().collect { downloadStatus ->
                        when (downloadStatus) {
                            is DownloadStatus.DownloadStarted ->
                                onDownloadProgress("Starting Gemini Nano download...")
                            is DownloadStatus.DownloadProgress ->
                                onDownloadProgress("Downloading Gemini Nano (${downloadStatus.totalBytesDownloaded / (1024 * 1024)} MB)...")
                            is DownloadStatus.DownloadCompleted ->
                                onDownloadProgress("Gemini Nano ready")
                            is DownloadStatus.DownloadFailed ->
                                throw downloadStatus.e
                        }
                    }
                    ModelReadiness.Ready
                }
                FeatureStatus.UNAVAILABLE -> ModelReadiness.Error(
                    "Gemini Nano (AICore) is unavailable on this device."
                )
                else -> ModelReadiness.Error("Unknown AICore status: $status")
            }
        } catch (e: GenAiException) {
            ModelReadiness.Error(formatGenAiError(e))
        } catch (e: Exception) {
            ModelReadiness.Error(e.localizedMessage ?: "Failed to initialize Gemini Nano")
        }
    }

    @OptIn(ExperimentalGenAiApi::class)
    suspend fun recommendCard(
        ownedCards: List<CardWithUserState>,
        compactOwnedCardsJson: String,
        merchant: PlaceCandidate
    ): RecommendationResult {
        if (ownedCards.isEmpty()) {
            return RecommendationResult.Error("No owned cards configured. Enable a card in CardPicker.")
        }

        val readiness = ensureModelReady()
        if (readiness is ModelReadiness.Error) {
            return RecommendationResult.Error(readiness.message)
        }

        val prompt = buildPrompt(compactOwnedCardsJson, merchant)

        return try {
            val model = getOrCreateModel()
            val baseRequest = GenerateContentRequest.Builder(TextPart(prompt)).build()
            val typedRequest = generateTypedContentRequest(baseRequest, CardRecommendation::class)
            val response = model.generateContent(typedRequest)
            val raw = response.candidates.firstOrNull()?.response
                ?: return RecommendationResult.Error("Gemini Nano returned no recommendation.")

            // Match to the owned card to guarantee exact wallet_position -> swipeCount consistency.
            val matched = ownedCards.firstOrNull {
                it.name.equals(raw.cardName.trim(), ignoreCase = true)
            } ?: ownedCards.firstOrNull {
                raw.cardName.contains(it.name, ignoreCase = true) ||
                    it.name.contains(raw.cardName, ignoreCase = true)
            }

            val normalized = if (matched != null) {
                raw.copy(
                    cardName = matched.name,
                    swipeCount = (matched.walletPosition - 1).coerceAtLeast(0)
                )
            } else {
                raw
            }

            RecommendationResult.Success(normalized, matched)
        } catch (e: GenAiException) {
            RecommendationResult.Error(formatGenAiError(e))
        } catch (e: Exception) {
            RecommendationResult.Error(e.localizedMessage ?: "On-device inference failed")
        }
    }

    fun close() {
        generativeModel?.close()
        generativeModel = null
    }

    private fun formatGenAiError(e: GenAiException): String {
        return "AICore error (${e.errorCode}): ${e.localizedMessage ?: "Inference blocked or unavailable"}"
    }

    companion object {
        fun buildPrompt(compactOwnedCardsJson: String, merchant: PlaceCandidate): String {
            val typesText = (listOfNotNull(merchant.primaryType) + merchant.types)
                .distinct()
                .joinToString(", ")
                .ifBlank { "unknown" }

            return """
                System: You are a credit card rewards optimizer. Pick the single best card from the user's owned cards for the given merchant. Prioritize unclaimed merchant-specific statement credits first, then highest points multiplier. If tied on 1x base rate, prefer Chase Sapphire Preferred. Return only the structured output.

                User Cards & Benefits:
                $compactOwnedCardsJson

                Merchant Context:
                Name: ${merchant.name}
                Types: $typesText
                Address/Area: ${merchant.vicinity.ifBlank { "Nearby" }}
            """.trimIndent()
        }
    }
}
