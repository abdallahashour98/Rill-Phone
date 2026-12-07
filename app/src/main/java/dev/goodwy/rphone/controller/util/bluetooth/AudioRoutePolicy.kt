package dev.goodwy.rphone.controller.util.bluetooth

import android.telecom.CallAudioState

/**
 * Pure route-cycling and endpoint-mapping helpers for in-call audio routing.
 */
object AudioRoutePolicy {
    private val cycleOrder = listOf(
        CallAudioState.ROUTE_EARPIECE,
        CallAudioState.ROUTE_WIRED_HEADSET,
        CallAudioState.ROUTE_SPEAKER,
        CallAudioState.ROUTE_BLUETOOTH
    )

    fun nextAudioRoute(currentRoute: Int, supportedRouteMask: Int): Int {
        val available = cycleOrder.filter { (supportedRouteMask and it) != 0 }
        if (available.isEmpty()) return currentRoute
        val currentIdx = available.indexOf(currentRoute)
        return if (currentIdx == -1) {
            available.first()
        } else {
            available[(currentIdx + 1) % available.size]
        }
    }

    /**
     * Maps android.telecom.CallEndpoint endpoint types (API 34+) to CallAudioState.ROUTE_* bitmasks.
     */
    fun endpointTypeToRoute(endpointType: Int): Int {
        return when (endpointType) {
            1 -> CallAudioState.ROUTE_EARPIECE      // CallEndpoint.TYPE_EARPIECE
            2 -> CallAudioState.ROUTE_BLUETOOTH     // CallEndpoint.TYPE_BLUETOOTH
            3 -> CallAudioState.ROUTE_WIRED_HEADSET // CallEndpoint.TYPE_WIRED_HEADSET
            4 -> CallAudioState.ROUTE_SPEAKER       // CallEndpoint.TYPE_SPEAKER
            5 -> CallAudioState.ROUTE_STREAMING     // CallEndpoint.TYPE_STREAMING
            else -> 0
        }
    }

    fun routeToEndpointType(route: Int): Int {
        return when (route) {
            CallAudioState.ROUTE_EARPIECE -> 1
            CallAudioState.ROUTE_BLUETOOTH -> 2
            CallAudioState.ROUTE_WIRED_HEADSET -> 3
            CallAudioState.ROUTE_SPEAKER -> 4
            CallAudioState.ROUTE_STREAMING -> 5
            else -> -1
        }
    }
}
