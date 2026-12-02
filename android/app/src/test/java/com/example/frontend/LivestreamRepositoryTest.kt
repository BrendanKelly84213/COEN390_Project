package com.example.frontend

import com.example.frontend.data.CameraSlotAssignment
import com.example.frontend.data.ControllerCameraState
import com.example.frontend.data.LivestreamRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivestreamRepositoryTest {

    @Test
    fun defaultStreamPath_namespacesByControllerDeviceIdAndSlot() {
        assertEquals(
            "cam_bc793d20d3ec5350_1",
            LivestreamRepository.defaultStreamPath("BC793D20D3EC5350", 1)
        )
        assertEquals(
            "cam_bc793d20d3ec5350_2",
            LivestreamRepository.defaultStreamPath("bc793d20d3ec5350", 2)
        )
        assertEquals(
            "cam1",
            LivestreamRepository.defaultStreamPath("", 1)
        )
    }

    @Test
    fun normalizeAndValidateStreamPath_handlesSlashesAndManifestSuffix() {
        assertEquals("cam1", LivestreamRepository.normalizeStreamPath("/cam1/"))
        assertEquals("cam_pi_1", LivestreamRepository.normalizeStreamPath("/cam_pi_1/index.m3u8"))
        assertTrue(LivestreamRepository.isValidStreamPath("cam_bc793d20_2"))
        assertFalse(LivestreamRepository.isValidStreamPath(""))
        assertFalse(LivestreamRepository.isValidStreamPath("bad path/with slash"))
    }

    @Test
    fun extractBaseUrlAndBuildHlsUrl_supportsDynamicTunnelHostUpdates() {
        val base = LivestreamRepository.extractBaseUrl(
            "https://example-tunnel.trycloudflare.com/cam/index.m3u8"
        )
        assertEquals("https://example-tunnel.trycloudflare.com", base)
        assertEquals(
            "https://example-tunnel.trycloudflare.com/cam_pi1_2/index.m3u8",
            LivestreamRepository.buildHlsUrl(base, "/cam_pi1_2/")
        )
    }

    @Test
    fun controllerCameraState_resolvesStreamOnlyForAssignedTerrarium() {
        val state = ControllerCameraState(
            deviceId = "pi_abc",
            baseUrl = "https://live.trycloudflare.com",
            slots = mapOf(
                1 to CameraSlotAssignment(1, "terrarium_a", "cam_pi_abc_1"),
                2 to CameraSlotAssignment(2, "terrarium_b", "cam_pi_abc_2")
            )
        )
        assertEquals(
            "https://live.trycloudflare.com/cam_pi_abc_1/index.m3u8",
            state.hlsUrlForTerrarium("terrarium_a")
        )
        assertEquals(
            "https://live.trycloudflare.com/cam_pi_abc_2/index.m3u8",
            state.hlsUrlForTerrarium("terrarium_b")
        )
        assertNull(state.hlsUrlForTerrarium("terrarium_c"))
    }
}
