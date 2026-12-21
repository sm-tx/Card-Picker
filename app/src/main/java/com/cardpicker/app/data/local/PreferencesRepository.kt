package com.cardpicker.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cardpicker.app.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "card_picker_prefs")

enum class WalletTriggerMode {
    OVERLAY,
    NOTIFICATION,
    BOTH
}

data class AppPreferences(
    val etag: String? = null,
    val lastSyncedAt: Long = 0L,
    val remoteCatalogUrl: String = DEFAULT_CATALOG_URL,
    val placesApiKey: String = BuildConfig.DEFAULT_PLACES_API_KEY,
    val autoTriggerEnabled: Boolean = false,
    val walletTriggerMode: WalletTriggerMode = WalletTriggerMode.OVERLAY
) {
    companion object {
        const val DEFAULT_CATALOG_URL =
            "https://raw.githubusercontent.com/example/cardpicker-rules/main/cards_v1.json"
    }
}

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val ETAG = stringPreferencesKey("etag")
        val LAST_SYNCED_AT = longPreferencesKey("last_synced_at")
        val REMOTE_CATALOG_URL = stringPreferencesKey("remote_catalog_url")
        val PLACES_API_KEY = stringPreferencesKey("places_api_key")
        val AUTO_TRIGGER_ENABLED = booleanPreferencesKey("auto_trigger_enabled")
        val WALLET_TRIGGER_MODE = stringPreferencesKey("wallet_trigger_mode")
    }

    val preferencesFlow: Flow<AppPreferences> = context.dataStore.data.map { prefs ->
        val modeName = prefs[Keys.WALLET_TRIGGER_MODE]
        val triggerMode = runCatching {
            if (modeName != null) WalletTriggerMode.valueOf(modeName) else WalletTriggerMode.OVERLAY
        }.getOrDefault(WalletTriggerMode.OVERLAY)

        AppPreferences(
            etag = prefs[Keys.ETAG],
            lastSyncedAt = prefs[Keys.LAST_SYNCED_AT] ?: 0L,
            remoteCatalogUrl = prefs[Keys.REMOTE_CATALOG_URL] ?: AppPreferences.DEFAULT_CATALOG_URL,
            placesApiKey = prefs[Keys.PLACES_API_KEY]?.takeIf { it.isNotBlank() }
                ?: BuildConfig.DEFAULT_PLACES_API_KEY,
            autoTriggerEnabled = prefs[Keys.AUTO_TRIGGER_ENABLED] ?: false,
            walletTriggerMode = triggerMode
        )
    }

    suspend fun getPreferences(): AppPreferences = preferencesFlow.first()

    suspend fun updateSyncMetadata(etag: String?, syncedAtMillis: Long) {
        context.dataStore.edit { prefs ->
            if (etag != null) {
                prefs[Keys.ETAG] = etag
            }
            prefs[Keys.LAST_SYNCED_AT] = syncedAtMillis
        }
    }

    suspend fun setRemoteCatalogUrl(url: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.REMOTE_CATALOG_URL] = url.trim()
        }
    }

    suspend fun setPlacesApiKey(apiKey: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PLACES_API_KEY] = apiKey.trim()
        }
    }

    suspend fun setAutoTriggerEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AUTO_TRIGGER_ENABLED] = enabled
        }
    }

    suspend fun setWalletTriggerMode(mode: WalletTriggerMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WALLET_TRIGGER_MODE] = mode.name
        }
    }
}
