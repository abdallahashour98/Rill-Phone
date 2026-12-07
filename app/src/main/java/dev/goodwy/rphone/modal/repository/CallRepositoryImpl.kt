package dev.goodwy.rphone.modal.repository

import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.goodwy.rphone.controller.util.bluetooth.AudioRoutePolicy
import dev.goodwy.rphone.modal.`interface`.CallAudioEndpoint
import dev.goodwy.rphone.modal.`interface`.CallSession
import dev.goodwy.rphone.modal.`interface`.ICallRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CallRepositoryImpl : ICallRepository {

    companion object {
        private const val TAG = "CallRepository"
    }

    private val _currentCallSession = MutableStateFlow<CallSession?>(null)
    override val currentCallSession: StateFlow<CallSession?> = _currentCallSession.asStateFlow()

    private val _allCalls = MutableStateFlow<List<Call>>(emptyList())
    override val allCalls: StateFlow<List<Call>> = _allCalls.asStateFlow()

    private val _audioState = MutableStateFlow<CallAudioState?>(null)
    override val audioState: StateFlow<CallAudioState?> = _audioState.asStateFlow()

    private val _audioEndpoints = MutableStateFlow<List<CallAudioEndpoint>>(emptyList())
    override val audioEndpoints: StateFlow<List<CallAudioEndpoint>> = _audioEndpoints.asStateFlow()

    private val _isActivityVisible = MutableStateFlow(false)
    override val isActivityVisible: StateFlow<Boolean> = _isActivityVisible.asStateFlow()

    private val _preferredCall = MutableStateFlow<Call?>(null)

    private var inCallService: InCallService? = null

    // API 34+ CallEndpoint backing store (keyed by CallEndpoint.identifier.toString())
    private val nativeEndpoints = linkedMapOf<String, Any>()
    private var currentEndpointId: String? = null
    private var currentEndpointRoute: Int = 0
    private var supportedEndpointMask: Int = 0
    private var isMutedState: Boolean = false

    fun bindService(service: InCallService) {
        this.inCallService = service
        @Suppress("DEPRECATION")
        val legacyState = try { service.callAudioState } catch (_: Exception) { null }
        if (legacyState != null) {
            _audioState.value = legacyState
            isMutedState = legacyState.isMuted
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                service.currentCallEndpoint?.let { onCallEndpointChanged(it) }
            } catch (_: Exception) {}
        }
    }

    fun unbindService() {
        this.inCallService = null
        resetAudioSession()
    }

    fun resetAudioSession() {
        nativeEndpoints.clear()
        currentEndpointId = null
        currentEndpointRoute = 0
        supportedEndpointMask = 0
        isMutedState = false
        _audioEndpoints.value = emptyList()
        _audioState.value = null
    }

    override fun updateCurrentCallSession(session: CallSession?) {
        _currentCallSession.value = session
    }

    override fun updateAllCalls(calls: List<Call>) {
        _allCalls.value = ArrayList(calls)
    }

    override fun updateAudioState(state: CallAudioState?) {
        _audioState.value = state
        if (state != null) {
            isMutedState = state.isMuted
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun onAvailableCallEndpointsChanged(endpoints: List<CallEndpoint>) {
        nativeEndpoints.clear()
        var mask = 0
        endpoints.forEach { ep ->
            val id = ep.identifier.toString()
            nativeEndpoints[id] = ep
            mask = mask or AudioRoutePolicy.endpointTypeToRoute(ep.endpointType)
        }
        supportedEndpointMask = mask
        publishAudioEndpoints()
        syncSyntheticAudioStateIfNeeded()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun onCallEndpointChanged(endpoint: CallEndpoint) {
        val id = endpoint.identifier.toString()
        if (!nativeEndpoints.containsKey(id)) {
            nativeEndpoints[id] = endpoint
        }
        currentEndpointId = id
        currentEndpointRoute = AudioRoutePolicy.endpointTypeToRoute(endpoint.endpointType)
        supportedEndpointMask = supportedEndpointMask or currentEndpointRoute
        publishAudioEndpoints()
        syncSyntheticAudioStateIfNeeded()
    }

    fun onMuteStateChanged(isMuted: Boolean) {
        isMutedState = isMuted
        syncSyntheticAudioStateIfNeeded()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun publishAudioEndpoints() {
        val mapped = nativeEndpoints.entries.mapNotNull { (id, raw) ->
            val ep = raw as? CallEndpoint ?: return@mapNotNull null
            val route = AudioRoutePolicy.endpointTypeToRoute(ep.endpointType)
            if (route == 0) return@mapNotNull null
            CallAudioEndpoint(
                id = id,
                name = ep.endpointName.toString(),
                route = route,
                isActive = id == currentEndpointId
            )
        }
        _audioEndpoints.value = mapped
    }

    private fun syncSyntheticAudioStateIfNeeded() {
        val existing = _audioState.value
        val route = if (currentEndpointRoute != 0) currentEndpointRoute else (existing?.route ?: CallAudioState.ROUTE_EARPIECE)
        val mask = if (supportedEndpointMask != 0) supportedEndpointMask else (existing?.supportedRouteMask ?: route)
        if (existing == null || existing.route != route || existing.supportedRouteMask != mask || existing.isMuted != isMutedState) {
            _audioState.value = CallAudioState(isMutedState, route, mask)
        }
    }

    override fun setIsActivityVisible(visible: Boolean) {
        _isActivityVisible.value = visible
    }

    override fun setPreferredCall(call: Call?) {
        _preferredCall.value = call
    }

    override fun getPreferredCall(): Call? = _preferredCall.value

    override fun answerCall() {
        val callToAnswer = _allCalls.value.find { it.state == Call.STATE_RINGING || it.state == Call.STATE_SIMULATED_RINGING }
            ?: _currentCallSession.value?.call
        try {
            callToAnswer?.answer(VideoProfile.STATE_AUDIO_ONLY)
        } catch (_: Exception) {}
    }

    override fun declineCall() {
        val call = _currentCallSession.value?.call ?: return
        val isRinging = call.state == Call.STATE_RINGING || call.state == Call.STATE_SIMULATED_RINGING
        try {
            if (isRinging && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                call.reject(Call.REJECT_REASON_DECLINED)
            } else {
                call.disconnect()
            }
        } catch (_: Exception) {
            try { call.disconnect() } catch (_: Exception) {}
        }
    }

    override fun mute(muted: Boolean) {
        try {
            inCallService?.setMuted(muted)
        } catch (e: Exception) {
            Log.w(TAG, "setMuted($muted) failed", e)
        }
    }

    override fun toggleMute() {
        val currentMute = _audioState.value?.isMuted ?: isMutedState
        mute(!currentMute)
    }

    override fun setAudioRoute(route: Int) {
        val service = inCallService ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val targetType = AudioRoutePolicy.routeToEndpointType(route)
            val matchingEndpoint = nativeEndpoints.values
                .filterIsInstance<CallEndpoint>()
                .firstOrNull { it.endpointType == targetType }
            if (matchingEndpoint != null) {
                requestEndpointChangeApi34(service, matchingEndpoint, fallbackRoute = route)
                return
            }
        }
        setLegacyAudioRoute(service, route)
    }

    override fun selectAudioEndpoint(endpointId: String) {
        val service = inCallService ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val endpoint = nativeEndpoints[endpointId] as? CallEndpoint
            if (endpoint != null) {
                val fallbackRoute = AudioRoutePolicy.endpointTypeToRoute(endpoint.endpointType)
                requestEndpointChangeApi34(service, endpoint, fallbackRoute = fallbackRoute)
                return
            }
        }
        val mapped = _audioEndpoints.value.firstOrNull { it.id == endpointId }
        if (mapped != null) {
            setLegacyAudioRoute(service, mapped.route)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun requestEndpointChangeApi34(
        service: InCallService,
        endpoint: CallEndpoint,
        fallbackRoute: Int
    ) {
        try {
            service.requestCallEndpointChange(
                endpoint,
                ContextCompat.getMainExecutor(service),
                object : OutcomeReceiver<Void, CallEndpointException> {
                    override fun onResult(result: Void?) {
                        // onCallEndpointChanged will publish the authoritative endpoint state.
                    }

                    override fun onError(error: CallEndpointException) {
                        Log.w(TAG, "requestCallEndpointChange(${endpoint.endpointName}) failed: ${error.message}")
                        if (fallbackRoute != 0) {
                            setLegacyAudioRoute(service, fallbackRoute)
                        }
                    }
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "requestCallEndpointChange threw, falling back to setAudioRoute", e)
            if (fallbackRoute != 0) {
                setLegacyAudioRoute(service, fallbackRoute)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun setLegacyAudioRoute(service: InCallService, route: Int) {
        try {
            service.setAudioRoute(route)
        } catch (e: Exception) {
            Log.w(TAG, "setAudioRoute($route) failed", e)
        }
    }

    override fun cycleAudioRoute() {
        val state = _audioState.value ?: return
        val current = state.route
        val supported = state.supportedRouteMask
        val nextRoute = AudioRoutePolicy.nextAudioRoute(current, supported)
        if (nextRoute != current) {
            setAudioRoute(nextRoute)
        }
    }

    override fun mergeCalls() {
        val inst = inCallService ?: return
        val calls = inst.calls ?: return
        if (calls.isEmpty()) return
        val activeCall = calls.find { it.state == Call.STATE_ACTIVE }
        val heldCall = calls.find { it.state == Call.STATE_HOLDING }

        try {
            if (activeCall != null && activeCall.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE)) {
                activeCall.mergeConference()
                return
            }
        } catch (e: Exception) {
            Log.w("CallService", "mergeConference failed: ${e.message}")
        }

        try {
            if (activeCall != null && heldCall != null) {
                activeCall.conference(heldCall)
            } else if (calls.size >= 2) {
                calls[0].conference(calls[1])
            }
        } catch (e: Exception) {
            Log.e("CallService", "Error conferencing calls: ${e.message}")
        }
    }
}
