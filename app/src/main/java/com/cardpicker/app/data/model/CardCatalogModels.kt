package com.cardpicker.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CardCatalogDto(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("updated_at") val updatedAt: String,
    val cards: List<CardRuleDto>
)

@Serializable
data class CardRuleDto(
    val id: String,
    val name: String,
    @SerialName("base_rate") val baseRate: String,
    val multipliers: List<MultiplierDto> = emptyList(),
    val credits: List<CreditDto> = emptyList()
)

@Serializable
data class MultiplierDto(
    val category: String,
    val rate: String,
    val excludes: List<String> = emptyList(),
    val examples: List<String> = emptyList(),
    @SerialName("valid_until") val validUntil: String? = null
)

@Serializable
data class CreditDto(
    val id: String,
    val name: String,
    val cadence: String,
    @SerialName("merchant_hint") val merchantHint: String,
    val excludes: List<String> = emptyList()
)

data class CardWithUserState(
    val id: String,
    val name: String,
    val baseRate: String,
    val multipliers: List<MultiplierDto>,
    val credits: List<CreditDto>,
    val isOwned: Boolean,
    val walletPosition: Int,
    val claimedCreditIds: Set<String>
)
