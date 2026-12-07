package dev.goodwy.rphone.controller.util.bluetooth

import android.content.Context
import android.media.AudioManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.util.Log
import dev.goodwy.rphone.controller.util.PreferenceManager

/**
 * Coordinates Bluetooth auto-routing and HAL voice-clarity hints without
 * fighting Telecom's ownership of cellular call audio.
 */
object BluetoothCallAudioHelper {
    private const val TAG = "BluetoothCallAudio"

    const val KEY_BT_AUTO_ROUTE = "bluetooth_auto_route_call"

    private val autoRoutedCallKeys = mutableSetOf<Int>()
    @Volatile
    private var userSelectedRouteInSession = false

    fun markUserSelectedRoute() {
        userSelectedRouteInSession = true
    }

    fun reset() {
        synchronized(autoRoutedCallKeys) {
            autoRoutedCallKeys.clear()
        }
        userSelectedRouteInSession = false
    }

    fun onCallRemoved(call: Call) {
        synchronized(autoRoutedCallKeys) {
            autoRoutedCallKeys.remove(System.identityHashCode(call))
        }
    }

    /**
     * Auto-routes to Bluetooth at most once per call, and ONLY after the call is
     * dialing/connecting/active (never while ringing, to avoid premature SCO setup
     * degrading codec negotiation to narrowband CVSD or stalling audio switching).
     */
    fun maybeAutoRouteToBluetooth(
        service: InCallService,
        call: Call?,
        bluetoothAvailable: Boolean,
        currentRoute: Int,
        routeToBluetooth: () -> Unit
    ) {
        if (call == null) return
        val prefs = PreferenceManager(service.applicationContext)
        if (!prefs.getBoolean(KEY_BT_AUTO_ROUTE, true)) return
        if (userSelectedRouteInSession) return
        if (!bluetoothAvailable || currentRoute == CallAudioState.ROUTE_BLUETOOTH) return

        val state = call.state
        val isReadyForVoice = state == Call.STATE_DIALING ||
            state == Call.STATE_CONNECTING ||
            state == Call.STATE_ACTIVE
        if (!isReadyForVoice) return

        // A second call must keep the route the user chose for the existing call.
        if (service.calls.any { it !== call && it.state != Call.STATE_DISCONNECTED }) return

        val key = System.identityHashCode(call)
        val shouldRoute = synchronized(autoRoutedCallKeys) {
            autoRoutedCallKeys.add(key)
        }
        if (!shouldRoute) return

        try {
            routeToBluetooth()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to route call to Bluetooth", e)
        }
    }

    /**
     * Requests Wideband Speech (mSBC 16kHz) and headset NREC on vendor audio HALs
     * when Bluetooth is active during a call, without altering AudioManager mode or SCO directly.
     */
    fun applyVoiceQualityParamsIfBluetooth(context: Context, route: Int, callState: Int?) {
        if (route != CallAudioState.ROUTE_BLUETOOTH) return
        if (callState != Call.STATE_ACTIVE && callState != Call.STATE_DIALING) return
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.setParameters("bt_headset_nrec=on")
            am.setParameters("wbs=on")
        } catch (e: Exception) {
            Log.d(TAG, "Bluetooth HAL parameter hint skipped: ${e.message}")
        }
    }
}
