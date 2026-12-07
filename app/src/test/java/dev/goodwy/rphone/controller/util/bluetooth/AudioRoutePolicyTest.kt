package dev.goodwy.rphone.controller.util.bluetooth

import android.telecom.CallAudioState
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioRoutePolicyTest {

    @Test
    fun `cycles cleanly across earpiece speaker and bluetooth without looping`() {
        val mask = CallAudioState.ROUTE_EARPIECE or
            CallAudioState.ROUTE_SPEAKER or
            CallAudioState.ROUTE_BLUETOOTH

        val r1 = AudioRoutePolicy.nextAudioRoute(CallAudioState.ROUTE_EARPIECE, mask)
        assertEquals(CallAudioState.ROUTE_SPEAKER, r1)

        val r2 = AudioRoutePolicy.nextAudioRoute(r1, mask)
        assertEquals(CallAudioState.ROUTE_BLUETOOTH, r2)

        val r3 = AudioRoutePolicy.nextAudioRoute(r2, mask)
        assertEquals(CallAudioState.ROUTE_EARPIECE, r3)
    }

    @Test
    fun `cycles cleanly when wired headset is present`() {
        val mask = CallAudioState.ROUTE_WIRED_HEADSET or
            CallAudioState.ROUTE_SPEAKER or
            CallAudioState.ROUTE_BLUETOOTH

        assertEquals(
            CallAudioState.ROUTE_SPEAKER,
            AudioRoutePolicy.nextAudioRoute(CallAudioState.ROUTE_WIRED_HEADSET, mask)
        )
        assertEquals(
            CallAudioState.ROUTE_BLUETOOTH,
            AudioRoutePolicy.nextAudioRoute(CallAudioState.ROUTE_SPEAKER, mask)
        )
        assertEquals(
            CallAudioState.ROUTE_WIRED_HEADSET,
            AudioRoutePolicy.nextAudioRoute(CallAudioState.ROUTE_BLUETOOTH, mask)
        )
    }

    @Test
    fun `maps CallEndpoint types to CallAudioState routes symmetrically`() {
        val pairs = listOf(
            1 to CallAudioState.ROUTE_EARPIECE,
            2 to CallAudioState.ROUTE_BLUETOOTH,
            3 to CallAudioState.ROUTE_WIRED_HEADSET,
            4 to CallAudioState.ROUTE_SPEAKER,
            5 to CallAudioState.ROUTE_STREAMING
        )
        pairs.forEach { (endpointType, route) ->
            assertEquals(route, AudioRoutePolicy.endpointTypeToRoute(endpointType))
            assertEquals(endpointType, AudioRoutePolicy.routeToEndpointType(route))
        }
    }
}
