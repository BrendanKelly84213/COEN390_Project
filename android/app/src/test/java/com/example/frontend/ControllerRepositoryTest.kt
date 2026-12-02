package com.example.frontend

import com.example.frontend.data.ControllerRepository
import com.example.frontend.data.PairedController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerRepositoryTest {

    @Test
    fun parseQrPayload_validBackendJson_returnsDeviceIdAndClaimCode() {
        val raw = """{"claim_code":"A7K9-2P3Q","device_id":"100000008a3f2c11"}"""
        val result = ControllerRepository.parseQrPayload(raw)

        assertTrue(result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals("100000008a3f2c11", payload.deviceId)
        assertEquals("A7K9-2P3Q", payload.claimCode)
    }

    @Test
    fun parseQrPayload_normalizesCasingAndWhitespace() {
        val raw = """  { "deviceId" : "100000008A3F2C11" , "claimCode" : "a7k92p3q" }  """
        val result = ControllerRepository.parseQrPayload(raw)

        assertTrue(result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals("100000008a3f2c11", payload.deviceId)
        assertEquals("A7K9-2P3Q", payload.claimCode)
    }

    @Test
    fun parseQrPayload_nonJsonUrl_fails() {
        val result = ControllerRepository.parseQrPayload("https://example.com/not-a-pi")
        assertTrue(result.isFailure)
    }

    @Test
    fun parseQrPayload_missingRequiredFields_fails() {
        val result = ControllerRepository.parseQrPayload("""{"device_id":"100000008a3f2c11"}""")
        assertTrue(result.isFailure)
    }

    @Test
    fun normalizeClaimCode_formatsEightCharCodeWithHyphen() {
        assertEquals("A7K9-2P3Q", ControllerRepository.normalizeClaimCode("a7k92p3q"))
        assertEquals("A7K9-2P3Q", ControllerRepository.normalizeClaimCode(" A7K9 - 2P3Q "))
        assertEquals("CUSTOM-OVERRIDE", ControllerRepository.normalizeClaimCode("custom-override"))
    }

    @Test
    fun pairedController_isOnline_respectsHeartbeatWindow() {
        val now = 1_000_000L
        val onlineController = PairedController(
            deviceId = "pi-1",
            claimCode = "A7K9-2P3Q",
            lastSeenMillis = now - 60_000L
        )
        val offlineController = PairedController(
            deviceId = "pi-2",
            claimCode = "A7K9-2P3Q",
            lastSeenMillis = now - 5 * 60_000L
        )
        val neverSeenController = PairedController(
            deviceId = "pi-3",
            claimCode = "A7K9-2P3Q",
            lastSeenMillis = null
        )

        assertTrue(onlineController.isOnline(nowMillis = now))
        assertFalse(offlineController.isOnline(nowMillis = now))
        assertFalse(neverSeenController.isOnline(nowMillis = now))
    }
}
