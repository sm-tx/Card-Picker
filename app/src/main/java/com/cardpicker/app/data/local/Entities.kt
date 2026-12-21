package com.cardpicker.app.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Remote-synced card rules table. Syncs atomically replace rows here
 * without ever touching [UserCardStateEntity].
 */
@Entity(tableName = "card_rules")
data class CardRuleEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "base_rate") val baseRate: String,
    @ColumnInfo(name = "multipliers_json") val multipliersJson: String,
    @ColumnInfo(name = "credits_json") val creditsJson: String,
    @ColumnInfo(name = "schema_version") val schemaVersion: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: String
)

/**
 * Local-only user state table. Preserves card ownership, Google Wallet
 * carousel position (1-indexed), and claimed periodic statement credits.
 */
@Entity(tableName = "user_card_state")
data class UserCardStateEntity(
    @PrimaryKey @ColumnInfo(name = "card_id") val cardId: String,
    @ColumnInfo(name = "is_owned") val isOwned: Boolean,
    @ColumnInfo(name = "wallet_position") val walletPosition: Int,
    @ColumnInfo(name = "claimed_credits_json") val claimedCreditsJson: String
)

/**
 * Local history of card recommendation invocations.
 */
@Entity(tableName = "invocation_history")
data class InvocationHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "timestamp_millis") val timestampMillis: Long,
    @ColumnInfo(name = "trigger_source") val triggerSource: String,
    @ColumnInfo(name = "merchant_name") val merchantName: String,
    @ColumnInfo(name = "recommended_card") val recommendedCard: String,
    val reason: String
)
