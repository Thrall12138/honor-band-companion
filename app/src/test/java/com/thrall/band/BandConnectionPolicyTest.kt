package com.thrall.band

import com.thrall.band.ble.BandConnectReason
import com.thrall.band.ble.PairedBand
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.eligibleAclTarget
import com.thrall.band.ble.isSupportedBandName
import com.thrall.band.ble.normalizeBandAddress
import com.thrall.band.ble.normalizeBandAddressOrNull
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.resolveBandTarget
import com.thrall.band.data.legacyProfileAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandConnectionPolicyTest {
    private val first = PairedBand("AA:00:00:00:00:01", "HONOR Band 11 Pro")
    private val second = PairedBand("AA:00:00:00:00:02", first.name)

    @Test
    fun targetIdentitySurvivesSameModelAndFiltersOtherAclEvents() {
        assertTrue(isSupportedBandName(first.name))
        assertTrue(isSupportedBandName("荣耀手环 11 Pro-7C9"))
        assertFalse(isSupportedBandName("HONOR Earbuds"))
        assertFalse(isSupportedBandName("HONOR Band 11"))
        assertEquals(first, resolveBandTarget(null, listOf(first)))
        assertNull(resolveBandTarget(null, listOf(first, second)))
        assertNull(resolveBandTarget(first.address, listOf(second)))
        assertTrue(eligibleAclTarget(first.address.lowercase(), first.address, listOf(first, second)))
        assertFalse(eligibleAclTarget(second.address, first.address, listOf(first, second)))
        assertFalse(eligibleAclTarget("AA:00:00:00:00:03", first.address, listOf(first, second)))
        assertFalse(eligibleAclTarget(null, first.address, listOf(first, second)))
    }

    @Test
    fun allReasonsHaveBoundedRetryBudgetsAndTargetAclCanAdvanceQueuedAttempt() {
        assertEquals(listOf(0L, 5_000L, 10_000L), BandConnectReason.GATT_LOST.delaysMs)
        assertEquals(listOf(0L, 5_000L), BandConnectReason.FOREGROUND.delaysMs)
        assertEquals(listOf(0L), BandConnectReason.OPERATION.delaysMs)
        assertTrue(BandConnectReason.TARGET_ACL.expedites)
        assertFalse(BandConnectReason.LISTENER_BOUND.expedites)
    }

    @Test
    fun linkConfirmationRequiresNegotiationValuesAndRejectsErrorAcks() {
        val fields = TlvBuilder().putByte(1, 2).putU16BE(2, 1018).putU16BE(3, 495)
        val negotiated = requireNotNull(SettingProtocol.parseLinkNegotiate(fields.toByteArray()))
        assertEquals(495, negotiated.mtuSize)
        assertNull(SettingProtocol.parseLinkNegotiate(TlvBuilder().putU32BE(0x7f, 100000).toByteArray()))
        assertNull(SettingProtocol.parseLinkNegotiate(fields.putU32BE(0x7f, 108001).toByteArray()))
        assertNull(SettingProtocol.parseLinkNegotiate(
            TlvBuilder().putByte(1, 2).putU16BE(2, 1018).putU16BE(3, 0).toByteArray()
        ))
    }

    @Test
    fun addressesNormalizeConsistentlyAcrossTargetSelectionAndProfileDatabases() {
        assertEquals("AA:BB:CC:DD:EE:FF", normalizeBandAddress("  aa:bb:cc:dd:ee:ff "))
        assertNull(normalizeBandAddressOrNull("   "))
        assertNull(normalizeBandAddressOrNull(null))
        assertEquals("AA:00:00:00:00:01", normalizeBandAddressOrNull(" aa:00:00:00:00:01 "))

        assertEquals(first, resolveBandTarget("  aa:00:00:00:00:01 ", listOf(first, second)))
        assertTrue(eligibleAclTarget(" aa:00:00:00:00:01 ", "AA:00:00:00:00:01", listOf(first, second)))

        assertEquals("AA:BB:CC:DD:EE:FF", legacyProfileAddress("band_health_AABBCCDDEEFF.db"))
        assertEquals("AA:BB:CC:DD:EE:FF", legacyProfileAddress("band_health_aabbccddeeff.db"))
        assertNull(legacyProfileAddress("band_health_aabbccddeeff.db-wal"))
        assertNull(legacyProfileAddress("band_health_aabbccddeeff.db-shm"))
        assertNull(legacyProfileAddress("honor_band_companion.db"))
    }
}
