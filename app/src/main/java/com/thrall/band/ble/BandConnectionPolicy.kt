package com.thrall.band.ble

import java.util.Locale

data class PairedBand(val address: String, val name: String)

internal enum class BandConnectReason(val delaysMs: List<Long>, val expedites: Boolean = false) {
    TARGET_ACL(listOf(0, 5_000, 10_000), true),
    GATT_LOST(listOf(0, 5_000, 10_000)),
    BLUETOOTH_ON(listOf(0, 5_000, 10_000)),
    MANUAL(listOf(0, 5_000, 10_000), true),
    TARGET_SELECTED(listOf(0, 5_000, 10_000), true),
    FOREGROUND(listOf(0, 5_000)),
    LISTENER_BOUND(listOf(0, 5_000)),
    PERMISSION_GRANTED(listOf(0, 5_000)),
    OPERATION(listOf(0))
}

internal fun resolveBandTarget(saved: String?, paired: Collection<PairedBand>): PairedBand? =
    if (saved == null) paired.singleOrNull() else paired.firstOrNull { it.address.equals(saved, ignoreCase = true) }

internal fun eligibleAclTarget(address: String?, saved: String?, paired: Collection<PairedBand>): Boolean =
    address != null && resolveBandTarget(saved, paired)?.address.equals(address, ignoreCase = true)

internal fun isSupportedBandName(name: String): Boolean {
    val normalized = name.lowercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '_' || it == '-' }
    return normalized.startsWith("honorband11pro") || normalized.startsWith("荣耀手环11pro")
}
