package com.cardpicker.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface CardDao {

    @Query("SELECT * FROM card_rules")
    fun observeCardRules(): Flow<List<CardRuleEntity>>

    @Query("SELECT * FROM card_rules")
    suspend fun getAllCardRules(): List<CardRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCardRules(rules: List<CardRuleEntity>)

    @Query("DELETE FROM card_rules WHERE id NOT IN (:activeIds)")
    suspend fun deleteRulesNotIn(activeIds: List<String>)

    @Transaction
    suspend fun replaceCardRulesAtomically(rules: List<CardRuleEntity>) {
        upsertCardRules(rules)
        if (rules.isNotEmpty()) {
            deleteRulesNotIn(rules.map { it.id })
        }
    }

    @Query("SELECT * FROM user_card_state ORDER BY wallet_position ASC")
    fun observeUserCardStates(): Flow<List<UserCardStateEntity>>

    @Query("SELECT * FROM user_card_state ORDER BY wallet_position ASC")
    suspend fun getAllUserCardStates(): List<UserCardStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserCardState(state: UserCardStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserCardStates(states: List<UserCardStateEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUserCardStatesIfAbsent(states: List<UserCardStateEntity>)

    @Query("SELECT * FROM invocation_history ORDER BY timestamp_millis DESC")
    fun observeInvocationHistory(): Flow<List<InvocationHistoryEntity>>

    @Insert
    suspend fun insertInvocationHistory(entry: InvocationHistoryEntity)

    @Query("DELETE FROM invocation_history")
    suspend fun clearInvocationHistory()
}
