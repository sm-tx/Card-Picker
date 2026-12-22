package com.cardpicker.app.service

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import com.cardpicker.app.CardPickerApp
import com.cardpicker.app.data.local.WalletTriggerMode
import com.cardpicker.app.ui.checkout.CheckoutBottomSheetActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WalletMonitorAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastTriggerMillis: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        ensureNotificationChannel(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""

        val isWalletWindow = pkg == GOOGLE_WALLET_PACKAGE ||
            (pkg == SYSTEM_UI_PACKAGE && cls.contains("Wallet", ignoreCase = true))

        if (!isWalletWindow) {
            // User switched away from Google Wallet (and not into CardPicker or transient system UI):
            // remove any active Wallet card recommendation notification.
            if (pkg != packageName && pkg !in TRANSIENT_SYSTEM_PACKAGES) {
                cancelNotification(this)
                lastTriggerMillis = 0L
            }
            return
        }

        // If Google Wallet transitioned to a payment-complete / NFC tap confirmation screen,
        // automatically dismiss the recommendation notification.
        if (isPaymentCompletedEvent(event)) {
            cancelNotification(this)
            return
        }

        val app = applicationContext as? CardPickerApp ?: return
        if (app.isCardPickerVisible) return

        val now = System.currentTimeMillis()
        if (now - lastTriggerMillis < COOLDOWN_MILLIS) return

        serviceScope.launch {
            val prefs = app.preferencesRepository.getPreferences()
            if (!prefs.autoTriggerEnabled) return@launch

            lastTriggerMillis = System.currentTimeMillis()
            val intent = Intent(this@WalletMonitorAccessibilityService, CheckoutBottomSheetActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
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
        serviceScope.cancel()
    }

    companion object {
        const val GOOGLE_WALLET_PACKAGE = "com.google.android.apps.walletnfcrel"
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        const val NOTIFICATION_ID = 2001
        private const val CHANNEL_ID = "wallet_checkout_prompt"
        private const val COOLDOWN_MILLIS = 30_000L
        private const val AUTO_DISMISS_MILLIS = 90_000L

        private val PAYMENT_DONE_KEYWORDS = listOf(
            "paid", "approved", "payment complete", "payment sent", "you paid"
        )

        private fun isPaymentCompletedEvent(event: AccessibilityEvent): Boolean {
            val cls = event.className?.toString()?.lowercase() ?: ""
            if (cls.contains("success") || cls.contains("receipt") || cls.contains("complete")) {
                return true
            }
            val eventText = event.text.joinToString(" ").lowercase()
            return PAYMENT_DONE_KEYWORDS.any { eventText.contains(it) }
        }

        private val TRANSIENT_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.google.android.permissioncontroller"
        )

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
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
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
