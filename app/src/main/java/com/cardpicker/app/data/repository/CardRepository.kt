package com.cardpicker.app.data.repository

import android.content.Context
import com.cardpicker.app.data.local.CardDao
import com.cardpicker.app.data.local.CardRuleEntity
import com.cardpicker.app.data.local.InvocationHistoryEntity
import com.cardpicker.app.data.local.PreferencesRepository
import com.cardpicker.app.data.local.UserCardStateEntity
import com.cardpicker.app.data.model.CardCatalogDto
import com.cardpicker.app.data.model.CardRuleDto
import com.cardpicker.app.data.model.CardWithUserState
import com.cardpicker.app.data.model.CreditDto
import com.cardpicker.app.data.model.MultiplierDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

sealed interface SyncResult {
    data object NotModified : SyncResult
    data class Updated(val cardCount: Int, val updatedAt: String) : SyncResult
    data class Error(val message: String) : SyncResult
}

@Serializable
private data class CompactOwnedCard(
    val id: String,
    val name: String,
    val wallet_position: Int,
    val base_rate: String,
    val multipliers: List<MultiplierDto>,
    val unclaimed_credits: List<CreditDto>
)

class CardRepository(
    private val context: Context,
    private val cardDao: CardDao,
    private val preferencesRepository: PreferencesRepository,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    val cardsFlow: Flow<List<CardWithUserState>> = combine(
        cardDao.observeCardRules(),
        cardDao.observeUserCardStates()
    ) { rules, states ->
        mergeRulesAndStates(rules, states)
    }

    val historyFlow: Flow<List<InvocationHistoryEntity>> = cardDao.observeInvocationHistory()

    suspend fun recordInvocation(
        triggerSource: String,
        merchantName: String,
        recommendedCard: String,
        reason: String
    ) = withContext(Dispatchers.IO) {
        cardDao.insertInvocationHistory(
            InvocationHistoryEntity(
                timestampMillis = System.currentTimeMillis(),
                triggerSource = triggerSource,
                merchantName = merchantName,
                recommendedCard = recommendedCard,
                reason = reason
            )
        )
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        cardDao.clearInvocationHistory()
    }

    suspend fun ensureSeedLoaded() = withContext(Dispatchers.IO) {
        val existingRules = cardDao.getAllCardRules()
        val seedJson = context.assets.open("cards_seed_v1.json").bufferedReader().use { it.readText() }
        val catalog = json.decodeFromString<CardCatalogDto>(seedJson)

        if (existingRules.isEmpty()) {
            cardDao.replaceCardRulesAtomically(catalog.toEntities())
        }

        val defaultStates = catalog.cards.mapIndexed { index, card ->
            UserCardStateEntity(
                cardId = card.id,
                isOwned = true,
                walletPosition = index + 1,
                claimedCreditsJson = "[]"
            )
        }
        // IGNORE conflict strategy guarantees user state is never overwritten.
        cardDao.insertUserCardStatesIfAbsent(defaultStates)
    }

    suspend fun getOwnedCardsSnapshot(): List<CardWithUserState> = withContext(Dispatchers.IO) {
        ensureSeedLoaded()
        val rules = cardDao.getAllCardRules()
        val states = cardDao.getAllUserCardStates()
        mergeRulesAndStates(rules, states).filter { it.isOwned }.sortedBy { it.walletPosition }
    }

    fun buildCompactOwnedCardsJson(ownedCards: List<CardWithUserState>): String {
        val compact = ownedCards
            .filter { it.isOwned }
            .sortedBy { it.walletPosition }
            .map { card ->
                val unclaimedCredits = card.credits.filterNot { it.id in card.claimedCreditIds }
                CompactOwnedCard(
                    id = card.id,
                    name = card.name,
                    wallet_position = card.walletPosition,
                    base_rate = card.baseRate,
                    multipliers = card.multipliers,
                    unclaimed_credits = unclaimedCredits
                )
            }
        return json.encodeToString(compact)
    }

    suspend fun setCardOwned(cardId: String, owned: Boolean) = withContext(Dispatchers.IO) {
        val allStates = cardDao.getAllUserCardStates().toMutableList()
        val targetIndex = allStates.indexOfFirst { it.cardId == cardId }
        if (targetIndex >= 0) {
            val updated = allStates[targetIndex].copy(isOwned = owned)
            allStates[targetIndex] = updated
            normalizeWalletPositions(allStates)
            cardDao.upsertUserCardStates(allStates)
        }
    }

    suspend fun updateOwnedCardOrder(orderedCardIds: List<String>) = withContext(Dispatchers.IO) {
        val allStates = cardDao.getAllUserCardStates().associateBy { it.cardId }.toMutableMap()
        orderedCardIds.forEachIndexed { index, cardId ->
            allStates[cardId]?.let { existing ->
                allStates[cardId] = existing.copy(walletPosition = index + 1)
            }
        }
        var nextPos = orderedCardIds.size + 1
        allStates.values
            .filter { it.cardId !in orderedCardIds }
            .sortedBy { it.walletPosition }
            .forEach { remaining ->
                allStates[remaining.cardId] = remaining.copy(walletPosition = nextPos++)
            }
        cardDao.upsertUserCardStates(allStates.values.toList())
    }

    suspend fun toggleCreditClaimed(cardId: String, creditId: String, claimed: Boolean) =
        withContext(Dispatchers.IO) {
            val state = cardDao.getAllUserCardStates().firstOrNull { it.cardId == cardId }
                ?: return@withContext
            val currentClaimed = decodeStringSet(state.claimedCreditsJson).toMutableSet()
            if (claimed) currentClaimed.add(creditId) else currentClaimed.remove(creditId)
            cardDao.upsertUserCardState(
                state.copy(claimedCreditsJson = json.encodeToString(currentClaimed.toList()))
            )
        }

    suspend fun syncFromRemote(bypassEtag: Boolean = false): SyncResult = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getPreferences()
        val url = prefs.remoteCatalogUrl
        if (url.isBlank()) {
            return@withContext SyncResult.Error("Remote catalog URL is empty")
        }

        val requestBuilder = Request.Builder().url(url)
        if (!bypassEtag && !prefs.etag.isNullOrBlank()) {
            requestBuilder.header("If-None-Match", prefs.etag)
        }

        try {
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                when (response.code) {
                    304 -> {
                        preferencesRepository.updateSyncMetadata(
                            etag = prefs.etag,
                            syncedAtMillis = System.currentTimeMillis()
                        )
                        SyncResult.NotModified
                    }
                    in 200..299 -> {
                        val body = response.body?.string()
                            ?: return@withContext SyncResult.Error("Empty response body")
                        val catalog = json.decodeFromString<CardCatalogDto>(body)
                        if (catalog.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
                            return@withContext SyncResult.Error(
                                "Unsupported schema_version: ${catalog.schemaVersion}"
                            )
                        }
                        if (catalog.cards.isEmpty()) {
                            return@withContext SyncResult.Error("Catalog contains no cards")
                        }

                        // Atomically update CardRulesTable ONLY; never overwrite UserCardStateTable.
                        cardDao.replaceCardRulesAtomically(catalog.toEntities())

                        // If new cards were introduced in remote catalog, add default unowned state if absent.
                        val existingIds = cardDao.getAllUserCardStates().map { it.cardId }.toSet()
                        val maxPos = cardDao.getAllUserCardStates().maxOfOrNull { it.walletPosition } ?: 0
                        val newStates = catalog.cards
                            .filter { it.id !in existingIds }
                            .mapIndexed { idx, card ->
                                UserCardStateEntity(
                                    cardId = card.id,
                                    isOwned = false,
                                    walletPosition = maxPos + idx + 1,
                                    claimedCreditsJson = "[]"
                                )
                            }
                        if (newStates.isNotEmpty()) {
                            cardDao.insertUserCardStatesIfAbsent(newStates)
                        }

                        val newEtag = response.header("ETag") ?: prefs.etag
                        preferencesRepository.updateSyncMetadata(
                            etag = newEtag,
                            syncedAtMillis = System.currentTimeMillis()
                        )
                        SyncResult.Updated(catalog.cards.size, catalog.updatedAt)
                    }
                    else -> SyncResult.Error("HTTP ${response.code}: ${response.message}")
                }
            }
        } catch (e: Exception) {
            SyncResult.Error(e.localizedMessage ?: "Sync failed")
        }
    }

    private fun normalizeWalletPositions(states: MutableList<UserCardStateEntity>) {
        val owned = states.filter { it.isOwned }.sortedBy { it.walletPosition }
        val unowned = states.filterNot { it.isOwned }.sortedBy { it.walletPosition }
        val reindexed = mutableListOf<UserCardStateEntity>()
        owned.forEachIndexed { idx, s -> reindexed.add(s.copy(walletPosition = idx + 1)) }
        unowned.forEachIndexed { idx, s -> reindexed.add(s.copy(walletPosition = owned.size + idx + 1)) }
        states.clear()
        states.addAll(reindexed)
    }

    private fun mergeRulesAndStates(
        rules: List<CardRuleEntity>,
        states: List<UserCardStateEntity>
    ): List<CardWithUserState> {
        val stateMap = states.associateBy { it.cardId }
        return rules.mapIndexed { idx, rule ->
            val state = stateMap[rule.id]
            CardWithUserState(
                id = rule.id,
                name = rule.name,
                baseRate = rule.baseRate,
                multipliers = decodeMultipliers(rule.multipliersJson),
                credits = decodeCredits(rule.creditsJson),
                isOwned = state?.isOwned ?: false,
                walletPosition = state?.walletPosition ?: (idx + 1),
                claimedCreditIds = decodeStringSet(state?.claimedCreditsJson ?: "[]")
            )
        }.sortedWith(compareBy<CardWithUserState> { !it.isOwned }.thenBy { it.walletPosition })
    }

    private fun CardCatalogDto.toEntities(): List<CardRuleEntity> = cards.map { card: CardRuleDto ->
        CardRuleEntity(
            id = card.id,
            name = card.name,
            baseRate = card.baseRate,
            multipliersJson = json.encodeToString(card.multipliers),
            creditsJson = json.encodeToString(card.credits),
            schemaVersion = schemaVersion,
            updatedAt = updatedAt
        )
    }

    private fun decodeMultipliers(raw: String): List<MultiplierDto> =
        runCatching { json.decodeFromString<List<MultiplierDto>>(raw) }.getOrDefault(emptyList())

    private fun decodeCredits(raw: String): List<CreditDto> =
        runCatching { json.decodeFromString<List<CreditDto>>(raw) }.getOrDefault(emptyList())

    private fun decodeStringSet(raw: String): Set<String> =
        runCatching { json.decodeFromString<List<String>>(raw).toSet() }.getOrDefault(emptySet())

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
    }
}
