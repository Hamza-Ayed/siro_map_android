package com.siro.maps

import com.siro.maps.service.SiroNavVoiceClips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiroNavVoiceClipsTest {
    @Test
    fun tunnelAndBridgeAtTheManeuver() {
        assertEquals("enter_tunnel_keep_left", SiroNavVoiceClips.envClipId("tunnel", null, -7, 20.0))
        assertEquals("take_bridge_slight_right", SiroNavVoiceClips.envClipId("bridge", null, 1, 20.0))
        assertEquals("take_bridge_now", SiroNavVoiceClips.envClipId("bridge", null, 2, 20.0))
    }

    @Test
    fun kobriInEgyptAndSaudi() {
        assertEquals("take_kobri_keep_right", SiroNavVoiceClips.envClipId("bridge", "kobri", 7, 10.0))
        assertEquals("enter_tunnel_keep_right", SiroNavVoiceClips.envClipId("tunnel", "kobri", 7, 10.0))
        assertEquals("then_take_kobri", SiroNavVoiceClips.thenEnvClipId("bridge", "kobri"))
    }

    @Test
    fun distanceBins() {
        assertEquals("after_200m_enter_tunnel", SiroNavVoiceClips.envClipId("tunnel", null, -7, 200.0))
        assertEquals("after_500m_take_kobri", SiroNavVoiceClips.envClipId("bridge", "kobri", -7, 500.0))
        assertNull(SiroNavVoiceClips.envClipId("tunnel", null, -7, 900.0))
    }
}

class SiroNavVoiceResolveTest {
    @Test
    fun resolvesLikeTheFlutterEngine() {
        assertEquals("turn_right_now", SiroNavVoiceClips.resolveClipId(2, 20.0))
        assertEquals("after_100m_turn_left", SiroNavVoiceClips.resolveClipId(-2, 100.0))
        assertEquals("after_300m_roundabout", SiroNavVoiceClips.resolveClipId(6, 320.0))
        assertEquals("after_100m_u_turn", SiroNavVoiceClips.resolveClipId(8, 110.0))
        assertEquals("after_1km_turn_right", SiroNavVoiceClips.resolveClipId(3, 1000.0))
        assertNull(SiroNavVoiceClips.resolveClipId(2, 5000.0))
        assertNull(SiroNavVoiceClips.resolveClipId(0, 20.0))
        assertEquals("roundabout_exit_2", SiroNavVoiceClips.resolveClipId(6, 20.0, 0, 2))
    }

    @Test
    fun envTakesPrecedenceAndChainFallsBack() {
        assertEquals("enter_tunnel_keep_left", SiroNavVoiceClips.resolveClipId(-7, 20.0, 0, null, "tunnel"))
        assertEquals("after_200m_take_kobri", SiroNavVoiceClips.resolveClipId(-7, 200.0, 2, null, "bridge", "kobri"))
        assertEquals("then_turn_left", SiroNavVoiceClips.chainClipId(-2) { true })
        assertEquals("turn_left_now", SiroNavVoiceClips.chainClipId(-2) { false })
        assertEquals("then_take_kobri", SiroNavVoiceClips.chainClipId(-7, null, "bridge", "kobri") { true })
    }
}
