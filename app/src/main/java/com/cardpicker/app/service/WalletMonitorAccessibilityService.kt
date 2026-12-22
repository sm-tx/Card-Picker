package com.cardpicker.app.service

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.app.NotificationCompat
import com.cardpicker.app.CardPickerApp
import com.cardpicker.app.ui.checkout.CheckoutBottomSheetActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WalletMonitorAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastTriggerMillis: Long = 0L

    /** True once we've triggered for the current Wallet visit; reset when the user leaves Wallet for a real app. */
    @Volatile
    private var walletSessionActive: Boolean = false

    private var lastNonWalletWindowMillis: Long = 0L

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                endSession("screen off")
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ensureNotificationChannel(this)
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    private fun endSession(reason: String) {
        if (walletSessionActive) {
            Log.d(TAG, "Session ended: $reason")
        }
        walletSessionActive = false
        cancelNotification(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                handleWindowsChanged()
                return
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> Unit
            else -> return
        }

        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""

        val isWalletWindow = pkg == GOOGLE_WALLET_PACKAGE ||
            (pkg == SYSTEM_UI_PACKAGE && cls.contains("wallet", ignoreCase = true))

        Log.d(TAG, "window: pkg=$pkg cls=$cls wallet=$isWalletWindow session=$walletSessionActive")

        if (!isWalletWindow) {
            if (!walletSessionActive || pkg == packageName) return

            val app = applicationContext as? CardPickerApp
            val now = System.currentTimeMillis()
            // Ignore window churn caused by CardPicker's own overlay opening/closing (prevents loops).
            if (app != null && (app.isCardPickerVisible || now - app.lastHiddenMillis < OWN_EXIT_GRACE_MILLIS)) {
                return
            }

            when {
                // Home screen or any other real app: Wallet was left.
                pkg !in TRANSIENT_SYSTEM_PACKAGES -> endSession("left to $pkg")
                // Back on the lock screen: Wallet was closed.
                pkg == SYSTEM_UI_PACKAGE && isKeyguardLocked() -> endSession("returned to lock screen")
                // Otherwise (notification shade over Wallet, keyboard): keep the session.
            }
            return
        }

        // If Google Wallet transitioned to a payment-complete / NFC tap confirmation screen,
        // automatically dismiss the recommendation notification.
        if (isPaymentCompletedEvent(event)) {
            cancelNotification(this)
            return
        }

        maybeTrigger()
    }

    private fun handleWindowsChanged() {
        val currentWindows = windows ?: return
        var walletVisible = false
        var cardPickerVisible = false

        for (w in currentWindows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val title = w.title?.toString()
            val rootPkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            if (rootPkg == packageName || title.equals("CardPicker", ignoreCase = true)) {
                cardPickerVisible = true
            }
            if (rootPkg == GOOGLE_WALLET_PACKAGE || title.equals("Wallet", ignoreCase = true)) {
                walletVisible = true
            }
        }

        if (walletVisible && !walletSessionActive && !cardPickerVisible) {
            Log.d(TAG, "windowsChanged: Wallet window detected (session=$walletSessionActive)")
            maybeTrigger()
        } else if (!walletVisible && walletSessionActive && !cardPickerVisible) {
            val app = applicationContext as? CardPickerApp
            val now = System.currentTimeMillis()
            if (app != null && (app.isCardPickerVisible || now - app.lastHiddenMillis < OWN_EXIT_GRACE_MILLIS)) {
                return
            }
            endSession("Wallet window closed")
        }
    }

    private fun maybeTrigger() {
        val app = applicationContext as? CardPickerApp ?: return
        if (app.isCardPickerVisible) return

        val now = System.currentTimeMillis()
        if (walletSessionActive) return
        if (now - lastTriggerMillis < MIN_RETRIGGER_MILLIS) return
        walletSessionActive = true
        lastTriggerMillis = now

        serviceScope.launch {
            val prefs = app.preferencesRepository.getPreferences()
            if (!prefs.autoTriggerEnabled) {
                walletSessionActive = false
                return@launch
            }
            Log.d(TAG, "Triggering recommendation (mode=${prefs.walletTriggerMode})")
            val intent = Intent(this@WalletMonitorAccessibilityService, CheckoutBottomSheetActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(CheckoutBottomSheetActivity.EXTRA_FROM_WALLET, true)
                putExtra(CheckoutBottomSheetActivity.EXTRA_TRIGGER_MODE, prefs.walletTriggerMode.name)
            }
            startActivity(intent)
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(screenOffReceiver) }
        serviceScope.cancel()
    }

    private fun isKeyguardLocked(): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return km.isKeyguardLocked
    }

    companion object {
        const val GOOGLE_WALLET_PACKAGE = "com.google.android.apps.walletnfcrel"
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val TAG = "CardPickerA11y"
        const val NOTIFICATION_ID = 2001
        private const val CHANNEL_ID = "wallet_checkout_prompt"
        private const val MIN_RETRIGGER_MILLIS = 4_000L
        private const val OWN_EXIT_GRACE_MILLIS = 1_500L
        private const val EXIT_ANIMATION_GRACE_MILLIS = 1_500L
        private const val AUTO_DISMISS_MILLIS = 90_000L

        private val PAYMENT_DONE_KEYWORDS = listOf(
            "paid", "approved", "payment complete", "payment sent", "you paid"
        )

        private val TRANSIENT_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.google.android.permissioncontroller"
        )

        private fun isPaymentCompletedEvent(event: AccessibilityEvent): Boolean {
            val cls = event.className?.toString()?.lowercase() ?: ""
            if (cls.contains("success") || cls.contains("receipt") || cls.contains("complete")) {
                return true
            }
            val eventText = event.text.joinToString(" ").lowercase()
            return PAYMENT_DONE_KEYWORDS.any { eventText.contains(it) }
        }

        fun postRecommendationNotification(
            context: Context,
            merchantName: String,
            cardName: String,
            reason: String
        ) {
            val app = context.applicationContext as? CardPickerApp
            if (app?.isCardPickerVisible == true) return

            ensureNotificationChannel(context)
            val intent = Intent(context, CheckoutBottomSheetActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("Use $cardName")
                .setContentText(reason)
                .setSubText(merchantName)
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(reason)
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setTimeoutAfter(AUTO_DISMISS_MILLIS)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, notification)
        }

        fun cancelNotification(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(NOTIFICATION_ID)
        }

        private fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Card Recommendations",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Shows which card to use when Google Wallet opens"
                }
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.createNotificationChannel(channel)
            }
        }
    }
}
