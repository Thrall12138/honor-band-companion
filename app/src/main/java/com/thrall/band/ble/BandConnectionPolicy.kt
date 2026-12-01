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

internal fun normalizeBandAddress(address: String): String = address.trim().uppercase(Locale.ROOT)

internal fun normalizeBandAddressOrNull(address: String?): String? =
    address?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)

internal fun resolveBandTarget(saved: String?, paired: Collection<PairedBand>): PairedBand? {
    val normalizedSaved = normalizeBandAddressOrNull(saved)
    return if (normalizedSaved == null) paired.singleOrNull()
    else paired.firstOrNull { normalizeBandAddress(it.address) == normalizedSaved }
}

internal fun eligibleAclTarget(address: String?, saved: String?, paired: Collection<PairedBand>): Boolean {
    val normalizedAddress = normalizeBandAddressOrNull(address) ?: return false
    val targetAddress = resolveBandTarget(saved, paired)?.address?.let(::normalizeBandAddress) ?: return false
    return targetAddress == normalizedAddress
}

internal fun isSupportedBandName(name: String): Boolean {
    val normalized = name.lowercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '_' || it == '-' }
    return normalized.startsWith("honorband11pro") || normalized.startsWith("荣耀手环11pro")
}
