package dev.goodwy.rphone.controller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Context.NOTIFICATION_SERVICE
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import kotlinx.coroutines.withContext
import android.net.Uri
import dev.goodwy.rphone.MainActivity
import dev.goodwy.rphone.R
import dev.goodwy.rphone.controller.util.MissedCallBadgeManager
import dev.goodwy.rphone.controller.util.PreferenceManager
import dev.goodwy.rphone.view.screen.BiometricCallActivity

class CallNotificationManager(
    private val context: Context,
    private val preferenceManager: PreferenceManager
) {
    companion object {
        const val CHANNEL_ID_LOW = "call_channel_low"
        const val CHANNEL_ID_HIGH = "call_channel_high"
        const val INCOMING_CHANNEL_ID = "incoming_call_channel_v4"
        const val FULLSCREEN_INCOMING_CHANNEL_ID = "fullscreen_incoming_call_channel_v4"
        const val MISSED_CHANNEL_ID = "missed_call_channel_v3"
        const val NOTIFICATION_ID = 101
    }

    // Repository of active missed call notifications
    private val activeMissedCallIds = mutableSetOf<Int>()
    private val createdChannels = mutableSetOf<String>()

    fun clearAllMissedCallNotifications(context: Context) {
        val nm = context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        // Delete all saved IDs
        activeMissedCallIds.forEach { id ->
            nm.cancel(id)
        }
        activeMissedCallIds.clear()
        // Also cancel any missed call notifications that survived across process restarts
        try {
            nm.activeNotifications?.forEach { sbn ->
                if (sbn.notification.channelId == MISSED_CHANNEL_ID) {
                    nm.cancel(sbn.tag, sbn.id)
                }
            }
        } catch (_: Exception) {
        }
    }

    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Whether an incoming call can be surfaced as a heads-up notification.
     * False when app notifications are disabled or the user lowered/blocked the incoming-call channel.
     */
    fun canShowIncomingCallNotification(): Boolean {
        if (!notificationManager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (!notificationManager.canUseFullScreenIntent()) return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val fullscreenCalls = preferenceManager.getBoolean(PreferenceManager.KEY_ALWAYS_FULLSCREEN_CALLS, false)
            val channelId = if (fullscreenCalls) FULLSCREEN_INCOMING_CHANNEL_ID else INCOMING_CHANNEL_ID
            val channel = notificationManager.getNotificationChannel(channelId) ?: return true // will be created as HIGH
            return channel.importance >= NotificationManager.IMPORTANCE_HIGH
        }
        return true
    }

    fun buildCallNotification(
        call: Call,
        contactName: String,
        contactPhoto: Bitmap?,
        audioState: CallAudioState?,
        high: Boolean = false
    ): Notification {
        val fullscreenCalls = preferenceManager.getBoolean(PreferenceManager.KEY_ALWAYS_FULLSCREEN_CALLS, false)
        val isRinging = call.state == Call.STATE_RINGING || call.state == Call.STATE_SIMULATED_RINGING
        val channelId = if (isRinging) {
            if (fullscreenCalls) FULLSCREEN_INCOMING_CHANNEL_ID else INCOMING_CHANNEL_ID
        } else {
            if (high) CHANNEL_ID_HIGH else CHANNEL_ID_LOW
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (isRinging) {
                val existing = notificationManager.getNotificationChannel(channelId)
                if (existing != null && existing.importance < NotificationManager.IMPORTANCE_HIGH) {
                    try {
                        notificationManager.deleteNotificationChannel(channelId)
                    } catch (_: Exception) {}
                    createdChannels.remove(channelId)
                }
            }
            if (!createdChannels.contains(channelId)) {
                val channel = if (isRinging) {
                    NotificationChannel(
                        channelId,
                        if (fullscreenCalls) context.getString(R.string.notif_channel_fullscreen_incoming_calls) else context.getString(R.string.notif_channel_incoming_calls),
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        enableVibration(true)
                        setBypassDnd(true)
                    }
                } else {
                    NotificationChannel(
                        if (high) CHANNEL_ID_HIGH else CHANNEL_ID_LOW,
                        if (high) "Call Notification on a Locked Screen" else context.getString(R.string.notif_channel_outgoing_calls),
                        if (high) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        enableVibration(false)
                    }
                }
                notificationManager.createNotificationChannel(channel)
                createdChannels.add(channelId)
            }
        }

        // Removed contactPhoto = getContactBitmap(photoUri) - handled via parameter

        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        val accountHandle = call.details.accountHandle
        val simLabel = accountHandle?.let {
            try {
                telecomManager.getPhoneAccount(it)?.label?.toString()
            } catch (_: SecurityException) { null }
        }

        val fullScreenIntent = Intent(context, CallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            if (isRinging) call.hashCode() else 0,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val handleNumber = call.details.handle?.schemeSpecificPart?.let { Uri.decode(it) } ?: ""
        val answerIntent = if (preferenceManager.shouldGateCallWithBiometric(handleNumber)) {
            Intent(context, BiometricCallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("NOTIFICATION_PENDING_ACTION", "ANSWER")
            }
        } else {
            Intent(context, CallActivity::class.java).apply {
                action = "ACTION_ANSWER"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("ANSWERED_FROM_NOTIFICATION", true)
                putExtra("AUTO_ANSWER_CALL", true)
            }
        }
        val answerPendingIntent = PendingIntent.getActivity(
            context,
            1,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declineIntent = Intent(context, CallService::class.java).apply { action = "DECLINE_CALL" }
        val declinePendingIntent = PendingIntent.getService(context, 2, declineIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val speakerIntent = Intent(context, CallService::class.java).apply { action = "TOGGLE_SPEAKER" }
        val speakerPendingIntent = PendingIntent.getService(context, 4, speakerIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val muteIntent = Intent(context, CallService::class.java).apply { action = "TOGGLE_MUTE" }
        val mutePendingIntent = PendingIntent.getService(context, 5, muteIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val isMuted = audioState?.isMuted ?: false
        val audioRoute = audioState?.route ?: CallAudioState.ROUTE_EARPIECE
        val audioLabel = when (audioRoute) {
            CallAudioState.ROUTE_SPEAKER -> context.getString(R.string.audio_route_speaker)
            CallAudioState.ROUTE_BLUETOOTH -> {
                val hasBtPerm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.BLUETOOTH_CONNECT
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                } else true
                val btName = if (hasBtPerm) {
                    try { audioState?.activeBluetoothDevice?.name } catch (_: Exception) { null }
                } else null
                btName ?: context.getString(R.string.audio_route_bluetooth)
            }
            CallAudioState.ROUTE_WIRED_HEADSET -> context.getString(R.string.audio_route_headset)
            else -> context.getString(R.string.audio_route_handset)
        }

        val contentText = buildString {
            append(
                context.getString(
                    when {
                        isRinging -> R.string.call_status_incoming
                        call in CallService.remoteWaitingCalls.value -> R.string.call_status_remote_waiting
                        else -> R.string.notif_active_call
                    }
                )
            )
            if (!simLabel.isNullOrEmpty()) {
                append(" ")
                append(context.getString(R.string.notif_via_sim, simLabel))
            }
        }

        val safeContactName = contactName.ifBlank { context.getString(R.string.label_unknown_number) }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val personBuilder = Person.Builder().setName(safeContactName).setImportant(true)
            if (contactPhoto != null) {
                personBuilder.setIcon(Icon.createWithBitmap(contactPhoto))
            }
            val person = personBuilder.build()

            val notificationColor = ContextCompat.getColor(context, R.color.notification_color)
            val builder = Notification.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_phone)
                .setContentTitle(safeContactName)
                .setContentText(contentText)
                .setCategory(Notification.CATEGORY_CALL)
                .setContentIntent(fullScreenPendingIntent)
                .setOngoing(true)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(!isRinging || CallActivity.userDismissedCallScreen)
                .setStyle(
                    if (isRinging) {
                        Notification.CallStyle.forIncomingCall(person, declinePendingIntent, answerPendingIntent)
                    } else {
                        Notification.CallStyle.forOngoingCall(person, declinePendingIntent)
                    }
                )
                .setColorized(true)
                .setColor(notificationColor)
                .addPerson(person)

            if (isRinging) {
                if (!CallActivity.userDismissedCallScreen) {
                    builder.setFullScreenIntent(fullScreenPendingIntent, true)
                }
                builder.setUsesChronometer(false)
                builder.setShowWhen(false)
            } else {
                val connectTime = call.details.connectTimeMillis
                if (call.state == Call.STATE_ACTIVE && connectTime > 0) {
                    builder.setWhen(connectTime)
                    builder.setUsesChronometer(true)
                    builder.setShowWhen(true)
                } else {
                    builder.setUsesChronometer(false)
                    builder.setShowWhen(false)
                }
            }

            if (!isRinging) {
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(context, R.drawable.ic_notif_speaker),
                        audioLabel,
                        speakerPendingIntent
                    ).build()
                )
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(context, if (isMuted) R.drawable.ic_notif_mic_off else R.drawable.ic_notif_mic_on),
                        if (isMuted) context.getString(R.string.unmute) else context.getString(R.string.mute),
                        mutePendingIntent
                    ).build()
                )
            }
            builder.build()
        } else {
            val personBuilder = androidx.core.app.Person.Builder()
                .setName(safeContactName)
                .setImportant(true)
            if (contactPhoto != null) {
                personBuilder.setIcon(IconCompat.createWithBitmap(contactPhoto))
            }
            val person = personBuilder.build()

            val builder = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_phone)
                .setContentTitle(safeContactName)
                .setContentText(contentText)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setFullScreenIntent(if (!CallActivity.userDismissedCallScreen) fullScreenPendingIntent else null, true)
                .setContentIntent(fullScreenPendingIntent)
                .setOngoing(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setSilent(!isRinging)
                .setOnlyAlertOnce(!isRinging || CallActivity.userDismissedCallScreen)
                .setDefaults(if (isRinging) NotificationCompat.DEFAULT_ALL else 0)
                .setStyle(
                    if (isRinging) {
                        NotificationCompat.CallStyle.forIncomingCall(
                            person,
                            declinePendingIntent,
                            answerPendingIntent
                        )
                    } else {
                        NotificationCompat.CallStyle.forOngoingCall(person, declinePendingIntent)
                    }
                )
                .setColorized(false)

            if (call.state == Call.STATE_ACTIVE) {
                val connectTime = call.details.connectTimeMillis
                if (connectTime > 0) {
                    builder.setWhen(connectTime)
                    builder.setUsesChronometer(true)
                    builder.setShowWhen(true)
                } else {
                    builder.setUsesChronometer(false)
                    builder.setShowWhen(false)
                }
            } else {
                builder.setUsesChronometer(false)
                builder.setShowWhen(false)
            }

            if (!isRinging) {
                builder.addAction(
                    R.drawable.ic_notif_speaker,
                    audioLabel,
                    speakerPendingIntent
                )
                builder.addAction(
                    if (isMuted) R.drawable.ic_notif_mic_off else R.drawable.ic_notif_mic_on,
                    if (isMuted) context.getString(R.string.unmute) else context.getString(R.string.mute),
                    mutePendingIntent
                )
            }
            builder.build()
        }
    }

    fun cancelNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }

    fun showBlockedNotification(number: String) {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID_LOW)
            .setSmallIcon(R.drawable.ic_close)
            .setContentTitle(context.getString(R.string.notif_blocked_call_title))
            .setContentText(context.getString(R.string.notif_blocked_call_text, number))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)

        notificationManager.notify(number.hashCode(), builder.build())
    }

    private val contactBitmapCache = android.util.LruCache<String, Bitmap>(20)

    suspend fun getContactBitmap(photoUri: String?): Bitmap? = withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (photoUri.isNullOrBlank()) return@withContext null
        contactBitmapCache.get(photoUri)?.let { return@withContext it }
        try {
            val uri = photoUri.toUri()
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, options)
            }

            val targetSize = 256
            var inSampleSize = 1
            if (options.outHeight > targetSize || options.outWidth > targetSize) {
                val halfHeight = options.outHeight / 2
                val halfWidth = options.outWidth / 2
                while ((halfHeight / inSampleSize) >= targetSize && (halfWidth / inSampleSize) >= targetSize) {
                    inSampleSize *= 2
                }
            }

            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val bitmap = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, decodeOptions)
            }
            if (bitmap != null) {
                contactBitmapCache.put(photoUri, bitmap)
            }
            bitmap
        } catch (_: Exception) {
            null
        }
    }

    suspend fun showMissedCallNotification(
        call: Call,
        contactName: String,
        photoUri: String?,
        missedCountForNumber: Int = 1,
        totalMissedCount: Int = missedCountForNumber,
        silentUpdate: Boolean = false
    ) {
        val number = call.details?.handle?.schemeSpecificPart?.let { Uri.decode(it) } ?: ""
        showMissedCallNotification(
            number = number,
            contactName = contactName,
            photoUri = photoUri,
            missedCountForNumber = missedCountForNumber,
            totalMissedCount = totalMissedCount,
            silentUpdate = silentUpdate
        )
    }

    suspend fun showMissedCallNotification(
        number: String,
        contactName: String,
        photoUri: String?,
        missedCountForNumber: Int = 1,
        totalMissedCount: Int = missedCountForNumber,
        silentUpdate: Boolean = false
    ) {
        val badgeEnabled = preferenceManager.isMissedCallIconBadgeEnabled()
        MissedCallBadgeManager.applyLauncherBadge(context, if (badgeEnabled) totalMissedCount else 0)

        if (!preferenceManager.isMissedCallNotificationsEnabled()) return

        val channel = NotificationChannel(
            MISSED_CHANNEL_ID,
            context.getString(R.string.notif_channel_missed_calls),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            enableVibration(true)
            setShowBadge(true)
        }
        notificationManager.createNotificationChannel(channel)

        val safeContactName = contactName.ifBlank {
            number.ifBlank { context.getString(R.string.label_unknown_number) }
        }
        val contactPhoto = getContactBitmap(photoUri)
        val rawHash = (number.ifBlank { "unknown" }).hashCode()
        val notificationId = if (rawHash == NOTIFICATION_ID || rawHash == 0) 10001 else rawHash
        activeMissedCallIds.add(notificationId)

        val intent = Intent(context, MainActivity::class.java).apply {
            action = "dev.goodwy.rphone.ACTION_VIEW_RECENTS"
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(context, 10, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val personBuilder = androidx.core.app.Person.Builder()
            .setName(safeContactName)
            .setImportant(true)

        if (contactPhoto != null) {
            personBuilder.setIcon(IconCompat.createWithBitmap(contactPhoto))
        }
        val person = personBuilder.build()

        val messageText = if (missedCountForNumber > 1) {
            "${context.getString(R.string.notif_missed_call_title)} ($missedCountForNumber)"
        } else {
            context.getString(R.string.notif_missed_call_title)
        }

        val effectiveNumberCount = if (badgeEnabled) missedCountForNumber.coerceAtLeast(1) else 0
        val builder = NotificationCompat.Builder(context, MISSED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone_missed)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silentUpdate)
            .setNumber(effectiveNumberCount)
            .setBadgeIconType(
                if (badgeEnabled) NotificationCompat.BADGE_ICON_SMALL else NotificationCompat.BADGE_ICON_NONE
            )
            .setColor(ContextCompat.getColor(context, R.color.notification_color))
            .setStyle(
                NotificationCompat.MessagingStyle(person)
                    .addMessage(
                        NotificationCompat.MessagingStyle.Message(
                            messageText,
                            System.currentTimeMillis(),
                            person
                        )
                    )
                    .setGroupConversation(false)
            )
            .setColorized(false)

        if (number.isNotBlank()) {
            val callActionIntent = Intent(context, NotificationActivity::class.java).apply {
                action = NotificationActivity.ACTION_CALL
                putExtra(NotificationActivity.EXTRA_NUMBER, number)
            }
            val callPendingIntent = PendingIntent.getActivity(
                context,
                notificationId,
                callActionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val smsActionIntent = Intent(context, NotificationActivity::class.java).apply {
                action = NotificationActivity.ACTION_SMS
                putExtra(NotificationActivity.EXTRA_NUMBER, number)
            }
            val smsPendingIntent = PendingIntent.getActivity(
                context,
                notificationId + 1,
                smsActionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_widget_call,
                    context.getString(R.string.notif_call_back),
                    callPendingIntent
                ).build()
            )
            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_message_filled,
                    context.getString(R.string.message),
                    smsPendingIntent
                ).build()
            )
        }

        val notification = builder.build()
        MissedCallBadgeManager.applyNotificationBadgeExtras(notification, effectiveNumberCount)
        notificationManager.notify(notificationId, notification)
    }
}
