package dev.honorband.companion.ble

import kotlinx.coroutines.flow.SharedFlow

interface BandTransport {
    val incomingPackets: SharedFlow<MbbPacket>
    suspend fun ensureConnected(): Boolean
    suspend fun request(mbbPayload: ByteArray, timeoutMs: Long = 10_000L): MbbPacket?
    suspend fun sendNoReply(mbbPayload: ByteArray): Boolean
}
