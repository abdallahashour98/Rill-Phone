package dev.goodwy.rphone.controller

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager
import dev.goodwy.rphone.R
import dev.goodwy.rphone.controller.util.MissedCallBadgeManager
import dev.goodwy.rphone.controller.util.PreferenceManager
import dev.goodwy.rphone.controller.util.normalizeNumberDigits
import dev.goodwy.rphone.widget.RecentCallsWidgetProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class MissedCallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelecomManager.ACTION_SHOW_MISSED_CALLS_NOTIFICATION) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val extraCount = intent.getIntExtra(TelecomManager.EXTRA_NOTIFICATION_COUNT, -1)
        val extraNumber = intent.getStringExtra(TelecomManager.EXTRA_NOTIFICATION_PHONE_NUMBER).orEmpty()

        MissedCallBadgeManager.ioScope.launch {
            try {
                try {
                    RecentCallsWidgetProvider.refresh(appContext)
                } catch (_: Exception) {
                }

                val koin = GlobalContext.getOrNull()
                dev.goodwy.rphone.controller.util.alias.CallerAliasManager.ensureInitialized(appContext)
                val prefs = koin?.getOrNull<PreferenceManager>() ?: PreferenceManager(appContext)
                val notificationManager = koin?.getOrNull<CallNotificationManager>()
                    ?: CallNotificationManager(appContext, prefs)
                val getCallerNameUseCase = koin?.getOrNull<GetCallerNameUseCase>()

                if (extraCount == 0) {
                    notificationManager.clearAllMissedCallNotifications(appContext)
                    MissedCallBadgeManager.applyLauncherBadge(appContext, 0)
                    return@launch
                }

                var unreadCalls = MissedCallBadgeManager.getUnreadMissedCalls(appContext)
                if (unreadCalls.isEmpty() && extraCount > 0) {
                    // Brief wait in case CallLogProvider hasn't committed the insert yet
                    delay(200L)
                    unreadCalls = MissedCallBadgeManager.getUnreadMissedCalls(appContext)
                }

                if (unreadCalls.isNotEmpty()) {
                    val totalCount = maxOf(unreadCalls.size, if (extraCount > 0) extraCount else 0)
                    val grouped = unreadCalls.groupBy { call ->
                        val digits = normalizeNumberDigits(call.number).filter { it.isDigit() }
                        if (digits.isNotEmpty()) digits.takeLast(9) else call.number
                    }

                    // Show/update up to the 5 most recent callers so the drawer isn't flooded
                    grouped.values.take(5).forEach { callsFromNumber ->
                        val latest = callsFromNumber.first()
                        val number = latest.number
                        val metadata = if (number.isNotBlank() && getCallerNameUseCase != null) {
                            try {
                                getCallerNameUseCase(number, latest.cachedName)
                            } catch (_: Exception) {
                                null
                            }
                        } else null

                        val contactName = metadata?.name?.takeIf { it.isNotBlank() }
                            ?: latest.cachedName?.takeIf { it.isNotBlank() }
                            ?: number.ifBlank { appContext.getString(R.string.label_unknown_number) }
                        val photoUri = metadata?.photoUri ?: latest.cachedPhotoUri

                        val silentUpdate = MissedCallBadgeManager.wasRecentlyNotified(number)
                        MissedCallBadgeManager.markRecentlyNotified(number)

                        notificationManager.showMissedCallNotification(
                            number = number,
                            contactName = contactName,
                            photoUri = photoUri,
                            missedCountForNumber = callsFromNumber.size,
                            totalMissedCount = totalCount,
                            silentUpdate = silentUpdate
                        )
                    }

                    MissedCallBadgeManager.applyLauncherBadge(appContext, totalCount)
                } else if (extraCount > 0) {
                    val metadata = if (extraNumber.isNotBlank() && getCallerNameUseCase != null) {
                        try {
                            getCallerNameUseCase(extraNumber, null)
                        } catch (_: Exception) {
                            null
                        }
                    } else null

                    val contactName = metadata?.name?.takeIf { it.isNotBlank() }
                        ?: extraNumber.ifBlank { appContext.getString(R.string.label_unknown_number) }
                    val photoUri = metadata?.photoUri

                    val silentUpdate = MissedCallBadgeManager.wasRecentlyNotified(extraNumber)
                    MissedCallBadgeManager.markRecentlyNotified(extraNumber)

                    notificationManager.showMissedCallNotification(
                        number = extraNumber,
                        contactName = contactName,
                        photoUri = photoUri,
                        missedCountForNumber = extraCount,
                        totalMissedCount = extraCount,
                        silentUpdate = silentUpdate
                    )
                } else {
                    MissedCallBadgeManager.syncBadge(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
