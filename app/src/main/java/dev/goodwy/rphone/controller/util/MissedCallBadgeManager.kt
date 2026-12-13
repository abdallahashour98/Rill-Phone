package dev.goodwy.rphone.controller.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class UnreadMissedCall(
    val id: Long,
    val number: String,
    val cachedName: String?,
    val cachedPhotoUri: String?,
    val date: Long
)

object MissedCallBadgeManager {

    /** Persistent IO scope that outlives CallService / BroadcastReceiver lifecycles. */
    val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val recentMissedNotifTimestamps = ConcurrentHashMap<String, Long>()
    private const val DEDUP_WINDOW_MS = 3_500L

    fun markRecentlyNotified(number: String) {
        val key = number.trim()
        val now = System.currentTimeMillis()
        recentMissedNotifTimestamps[key] = now
        // Prune stale entries
        recentMissedNotifTimestamps.entries.removeIf { now - it.value > 30_000L }
    }

    fun wasRecentlyNotified(number: String): Boolean {
        val key = number.trim()
        val ts = recentMissedNotifTimestamps[key] ?: return false
        return System.currentTimeMillis() - ts <= DEDUP_WINDOW_MS
    }

    fun hasCallLogPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED

    fun getUnreadMissedCalls(context: Context): List<UnreadMissedCall> {
        if (!hasCallLogPermission(context)) return emptyList()
        val prefs = PreferenceManager(context)
        val lastSeenTs = prefs.getLong(PreferenceManager.KEY_MISSED_CALL_LAST_SEEN_TS, 0L)
        val showBlocked = prefs.getInt(PreferenceManager.KEY_BLOCK_LOG_VISIBILITY, 0) == 1

        val results = mutableListOf<UnreadMissedCall>()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.CACHED_PHOTO_URI,
            CallLog.Calls.DATE
        )
        val selection = "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.NEW} = 1"
        val selectionArgs = arrayOf(CallLog.Calls.MISSED_TYPE.toString())

        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
                val numberIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val photoIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_PHOTO_URI)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)

                while (cursor.moveToNext()) {
                    val date = if (dateIdx != -1) cursor.getLong(dateIdx) else 0L
                    if (lastSeenTs > 0L && date <= lastSeenTs) continue

                    val number = if (numberIdx != -1) cursor.getString(numberIdx).orEmpty() else ""
                    if (!showBlocked && number.isNotBlank() && BlockedNumbersManager.isBlocked(context, number)) {
                        continue
                    }

                    results.add(
                        UnreadMissedCall(
                            id = if (idIdx != -1) cursor.getLong(idIdx) else 0L,
                            number = number,
                            cachedName = if (nameIdx != -1) cursor.getString(nameIdx) else null,
                            cachedPhotoUri = if (photoIdx != -1) cursor.getString(photoIdx) else null,
                            date = date
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return results
    }

    fun getUnreadMissedCallCount(context: Context): Int = getUnreadMissedCalls(context).size

    @SuppressLint("MissingPermission")
    fun markMissedCallsAsRead(context: Context) {
        val prefs = PreferenceManager(context)
        prefs.setLong(PreferenceManager.KEY_MISSED_CALL_LAST_SEEN_TS, System.currentTimeMillis())

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val values = ContentValues().apply {
                    put(CallLog.Calls.NEW, 0)
                    put(CallLog.Calls.IS_READ, 1)
                }
                val where = "${CallLog.Calls.TYPE} = ? AND (${CallLog.Calls.NEW} = 1 OR ${CallLog.Calls.IS_READ} = 0)"
                context.contentResolver.update(
                    CallLog.Calls.CONTENT_URI,
                    values,
                    where,
                    arrayOf(CallLog.Calls.MISSED_TYPE.toString())
                )
            } catch (_: Exception) {
                try {
                    val values = ContentValues().apply {
                        put(CallLog.Calls.NEW, 0)
                    }
                    val where = "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.NEW} = 1"
                    context.contentResolver.update(
                        CallLog.Calls.CONTENT_URI,
                        values,
                        where,
                        arrayOf(CallLog.Calls.MISSED_TYPE.toString())
                    )
                } catch (_: Exception) {
                }
            }
        }

        try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            telecomManager?.cancelMissedCallsNotification()
        } catch (_: Exception) {
        }

        applyLauncherBadge(context, 0)
    }

    fun markMissedCallsAsReadAsync(context: Context) {
        val appContext = context.applicationContext
        ioScope.launch {
            markMissedCallsAsRead(appContext)
        }
    }

    fun syncBadge(context: Context, minCount: Int = 0) {
        val prefs = PreferenceManager(context)
        if (!prefs.isMissedCallIconBadgeEnabled()) {
            applyLauncherBadge(context, 0)
            return
        }
        val dbCount = getUnreadMissedCallCount(context)
        applyLauncherBadge(context, maxOf(dbCount, minCount))
    }

    fun syncBadgeAsync(context: Context, minCount: Int = 0) {
        val appContext = context.applicationContext
        ioScope.launch {
            syncBadge(appContext, minCount)
        }
    }

    /**
     * Resolves the currently active launcher component (activity-alias or main activity)
     * so OEM launchers (Samsung, Xiaomi, Huawei, Sony, etc.) receive the exact class name.
     */
    fun getLauncherComponent(context: Context): ComponentName? {
        val pm = context.packageManager
        try {
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(context.packageName)
            }
            val resolveInfo = pm.queryIntentActivities(mainIntent, 0).firstOrNull()
            if (resolveInfo?.activityInfo != null) {
                return ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name)
            }
        } catch (_: Exception) {
        }
        return try {
            pm.getLaunchIntentForPackage(context.packageName)?.component
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Applies the missed call count badge across Android OEM launchers.
     * Note: Android 8+ launchers (Pixel, OneUI 5+, HyperOS, etc.) also read Notification.number
     * from active notifications on channels with setShowBadge(true).
     */
    fun applyLauncherBadge(context: Context, rawCount: Int) {
        val prefs = PreferenceManager(context)
        val count = if (prefs.isMissedCallIconBadgeEnabled()) rawCount.coerceAtLeast(0) else 0
        val pkg = context.packageName
        val component = getLauncherComponent(context)
        val className = component?.className ?: "$pkg.MainActivityDefaultIcon"

        // 1. Standard / Samsung / LG / Asus / Nova / Apex generic badge broadcast
        try {
            val intent = Intent("android.intent.action.BADGE_COUNT_UPDATE").apply {
                putExtra("badge_count", count)
                putExtra("badge_count_package_name", pkg)
                putExtra("badge_count_class_name", className)
            }
            context.sendBroadcast(intent)
        } catch (_: Exception) {
        }

        // 2. Samsung TouchWiz / legacy badge ContentProvider fallback
        try {
            val uri = "content://com.sec.badge/apps".toUri()
            val values = ContentValues().apply {
                put("package", pkg)
                put("class", className)
                put("badgecount", count)
            }
            val updated = context.contentResolver.update(
                uri,
                values,
                "package=? AND class=?",
                arrayOf(pkg, className)
            )
            if (updated == 0 && count > 0) {
                context.contentResolver.insert(uri, values)
            }
        } catch (_: Exception) {
        }

        // 3. Xiaomi MIUI / HyperOS broadcast fallback
        try {
            val miuiIntent = Intent("android.intent.action.APPLICATION_MESSAGE_UPDATE").apply {
                putExtra("android.intent.extra.update_application_component_name", "$pkg/$className")
                putExtra("android.intent.extra.update_application_message_text", if (count == 0) "" else count.toString())
            }
            context.sendBroadcast(miuiIntent)
        } catch (_: Exception) {
        }

        // 4. Huawei / Honor launcher badge
        try {
            val extras = Bundle().apply {
                putString("package", pkg)
                putString("class", className)
                putInt("badgenumber", count)
            }
            context.contentResolver.call(
                "content://com.huawei.android.launcher.settings/badge/".toUri(),
                "change_badge",
                null,
                extras
            )
        } catch (_: Exception) {
        }

        // 5. Oppo / Realme / OnePlus (ColorOS)
        try {
            val extras = Bundle().apply {
                putInt("app_badge_count", count)
            }
            context.contentResolver.call(
                "content://com.android.badge/badge".toUri(),
                "setAppBadgeCount",
                null,
                extras
            )
        } catch (_: Exception) {
        }
        try {
            val oppoIntent = Intent("com.oppo.unsettledevent").apply {
                putExtra("pakeageName", pkg)
                putExtra("packageName", pkg)
                putExtra("number", count)
                putExtra("upgradeNumber", count)
            }
            context.sendBroadcast(oppoIntent)
        } catch (_: Exception) {
        }

        // 6. Vivo launcher badge
        try {
            val vivoIntent = Intent("launcher.action.CHANGE_APPLICATION_NOTIFICATION_NUM").apply {
                putExtra("packageName", pkg)
                putExtra("className", className)
                putExtra("notificationNum", count)
            }
            context.sendBroadcast(vivoIntent)
        } catch (_: Exception) {
        }

        // 7. Sony Xperia launcher badge
        try {
            val sonyIntent = Intent("com.sonyericsson.home.action.UPDATE_BADGE").apply {
                putExtra("com.sonyericsson.home.intent.extra.badge.PACKAGE_NAME", pkg)
                putExtra("com.sonyericsson.home.intent.extra.badge.ACTIVITY_NAME", className)
                putExtra("com.sonyericsson.home.intent.extra.badge.MESSAGE", if (count == 0) "" else count.toString())
                putExtra("com.sonyericsson.home.intent.extra.badge.SHOW_MESSAGE", count > 0)
            }
            context.sendBroadcast(sonyIntent)
        } catch (_: Exception) {
        }

        // 8. HTC Sense launcher badge
        try {
            val htcCountIntent = Intent("com.htc.launcher.action.SET_NOTIFICATION").apply {
                putExtra("com.htc.launcher.extra.COMPONENT", component?.flattenToShortString() ?: "$pkg/$className")
                putExtra("com.htc.launcher.extra.COUNT", count)
            }
            context.sendBroadcast(htcCountIntent)

            val htcShortcutIntent = Intent("com.htc.launcher.action.UPDATE_SHORTCUT").apply {
                putExtra("packagename", pkg)
                putExtra("count", count)
            }
            context.sendBroadcast(htcShortcutIntent)
        } catch (_: Exception) {
        }
    }

    /**
     * Attaches MIUI / HyperOS extraNotification messageCount to a Notification so Xiaomi
     * launchers show the exact numeric badge on the app icon.
     */
    fun applyNotificationBadgeExtras(notification: Notification, count: Int) {
        try {
            val field = notification.javaClass.getDeclaredField("extraNotification")
            field.isAccessible = true
            val extraNotification = field.get(notification) ?: return
            val setCount = extraNotification.javaClass.getDeclaredMethod("setMessageCount", Int::class.javaPrimitiveType)
            setCount.invoke(extraNotification, count.coerceAtLeast(0))
        } catch (_: Exception) {
        }
    }
}
