package com.cardpicker.app

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import com.cardpicker.app.ai.CardRecommendationEngine
import com.cardpicker.app.data.local.CardDatabase
import com.cardpicker.app.data.local.PreferencesRepository
import com.cardpicker.app.data.repository.CardRepository
import com.cardpicker.app.data.sync.BenefitsSyncWorker
import com.cardpicker.app.location.LocationRepository
import com.cardpicker.app.location.PlacesRepository
import com.cardpicker.app.service.WalletMonitorAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class CardPickerApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var isCardPickerVisible: Boolean = false
        private set

    /** When CardPicker last went to the background; used to ignore window events from our own exit. */
    @Volatile
    var lastHiddenMillis: Long = 0L
        private set

    private var resumedActivityCount: Int = 0

    /** App-wide engine so Gemini Nano stays loaded between invocations (avoids cold start). */
    val recommendationEngine: CardRecommendationEngine by lazy { CardRecommendationEngine() }

    lateinit var database: CardDatabase
        private set
    lateinit var preferencesRepository: PreferencesRepository
        private set
    lateinit var cardRepository: CardRepository
        private set
    lateinit var locationRepository: LocationRepository
        private set
    lateinit var placesRepository: PlacesRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = CardDatabase.getInstance(this)
        preferencesRepository = PreferencesRepository(this)
        cardRepository = CardRepository(
            context = this,
            cardDao = database.cardDao(),
            preferencesRepository = preferencesRepository
        )
        locationRepository = LocationRepository(this)
        placesRepository = PlacesRepository(this, preferencesRepository)

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumedActivityCount++
                isCardPickerVisible = true
                // Requirement 7: No notification shown while CardPicker is open.
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(WalletMonitorAccessibilityService.NOTIFICATION_ID)
            }

            override fun onActivityPaused(activity: Activity) {
                resumedActivityCount = (resumedActivityCount - 1).coerceAtLeast(0)
                isCardPickerVisible = resumedActivityCount > 0
                if (!isCardPickerVisible) lastHiddenMillis = System.currentTimeMillis()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        appScope.launch {
            cardRepository.ensureSeedLoaded()
        }
        // Pre-warm Gemini Nano in the background so the first checkout is fast.
        appScope.launch {
            runCatching { recommendationEngine.ensureModelReady() }
        }
        BenefitsSyncWorker.schedule(this)
    }
}
