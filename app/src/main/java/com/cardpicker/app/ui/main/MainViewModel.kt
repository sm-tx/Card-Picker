package com.cardpicker.app.ui.main

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cardpicker.app.CardPickerApp
import com.cardpicker.app.data.local.AppPreferences
import com.cardpicker.app.data.local.InvocationHistoryEntity
import com.cardpicker.app.data.local.WalletTriggerMode
import com.cardpicker.app.data.model.CardWithUserState
import com.cardpicker.app.data.repository.SyncResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as CardPickerApp

    val cards: StateFlow<List<CardWithUserState>> = app.cardRepository.cardsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val history: StateFlow<List<InvocationHistoryEntity>> = app.cardRepository.historyFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val preferences: StateFlow<AppPreferences> = app.preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppPreferences())

    fun clearHistory() {
        viewModelScope.launch {
            app.cardRepository.clearHistory()
        }
    }

    private val _syncStatus = MutableStateFlow<String?>(null)
    val syncStatus: StateFlow<String?> = _syncStatus.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    fun setCardOwned(cardId: String, owned: Boolean) {
        viewModelScope.launch {
            app.cardRepository.setCardOwned(cardId, owned)
        }
    }

    fun moveOwnedCard(fromIndex: Int, toIndex: Int) {
        val owned = cards.value.filter { it.isOwned }.toMutableList()
        if (fromIndex !in owned.indices || toIndex !in owned.indices || fromIndex == toIndex) return
        val item = owned.removeAt(fromIndex)
        owned.add(toIndex, item)
        viewModelScope.launch {
            app.cardRepository.updateOwnedCardOrder(owned.map { it.id })
        }
    }

    fun toggleCreditClaimed(cardId: String, creditId: String, claimed: Boolean) {
        viewModelScope.launch {
            app.cardRepository.toggleCreditClaimed(cardId, creditId, claimed)
        }
    }

    fun savePlacesApiKey(apiKey: String) {
        viewModelScope.launch {
            app.preferencesRepository.setPlacesApiKey(apiKey)
        }
    }

    fun saveRemoteCatalogUrl(url: String) {
        viewModelScope.launch {
            app.preferencesRepository.setRemoteCatalogUrl(url)
        }
    }

    fun setAutoTriggerEnabled(enabled: Boolean) {
        viewModelScope.launch {
            app.preferencesRepository.setAutoTriggerEnabled(enabled)
        }
    }

    fun setWalletTriggerMode(mode: WalletTriggerMode) {
        viewModelScope.launch {
            app.preferencesRepository.setWalletTriggerMode(mode)
        }
    }

    fun syncNow() {
        if (_isSyncing.value) return
        viewModelScope.launch {
            _isSyncing.value = true
            _syncStatus.value = "Syncing..."
            _syncStatus.value = when (val result = app.cardRepository.syncFromRemote(bypassEtag = false)) {
                is SyncResult.NotModified -> "Already up to date (304 Not Modified)"
                is SyncResult.Updated -> "Updated ${result.cardCount} cards (v${result.updatedAt})"
                is SyncResult.Error -> "Sync failed: ${result.message}"
            }
            _isSyncing.value = false
        }
    }
}
