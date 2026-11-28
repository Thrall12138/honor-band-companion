package com.thrall.band.ble.protocol

import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer

internal object StressFileProtocol {
    const val SERVICE = 0x2C
    const val DATA = 0x05
    private const val MAX_FILE_BYTES = 256 * 1024
    private const val HEADER_BYTES = 48
    private const val RECORD_BYTES = 66
    private const val CHUNK_HEADER_BYTES = 6

    data class FileInfo(val id: Int, val size: Int)
    data class TransferInfo(val chunkSize: Int, val windowSize: Int)

    fun open(startSec: Long, endSec: Long): ByteArray = TlvCodec.buildMessage(SERVICE, 0x01) {
        putUtf8(0x01, "rrisqi_data.bin")
        putByte(0x02, 0x10)
        putU32BE(0x05, startSec)
        putU32BE(0x06, endSec)
    }

    fun negotiate(id: Int): ByteArray = TlvCodec.buildMessage(SERVICE, 0x03) {
        putByte(0x01, id)
        putEmpty(0x02)
        putEmpty(0x03)
        putEmpty(0x04)
        putEmpty(0x05)
    }

    fun readRange(id: Int, offset: Int, size: Int): ByteArray = TlvCodec.buildMessage(SERVICE, 0x04) {
        putByte(0x01, id)
        putU32BE(0x02, offset.toLong())
        putU32BE(0x03, size.toLong())
    }

    fun close(id: Int, received: Boolean): ByteArray = TlvCodec.buildMessage(SERVICE, 0x06) {
        putByte(0x01, id)
        putByte(0x02, if (received) 1 else 3)
    }

    fun parseFileInfo(packet: MbbPacket?): FileInfo? {
        val fields = fields(packet) ?: return null
        val id = fields[0x03]?.takeIf { it in 0..255 } ?: return null
        val size = fields[0x04]?.takeIf { it in 0..MAX_FILE_BYTES } ?: return null
        return FileInfo(id, size)
    }

    fun parseTransferInfo(packet: MbbPacket?, id: Int): TransferInfo? {
        val fields = fields(packet) ?: return null
        if (fields[0x01] != null && fields[0x01] != id) return null
        val chunkSize = fields[0x03]?.takeIf { it in 1..0xFFFF } ?: return null
        val windowSize = fields[0x04]?.takeIf { it >= chunkSize && it <= chunkSize.toLong() * 256 } ?: return null
        return TransferInfo(chunkSize, windowSize)
    }

    private fun fields(packet: MbbPacket?): Map<Int, Int>? {
        if (packet == null || packet.isEncrypted ||
            (packet.errorCode >= 0 && packet.errorCode != SettingProtocol.STATUS_SUCCESS)
        ) return null
        val cursor = TlvCursor(packet.body)
        val fields = mutableMapOf<Int, Int>()
        while (cursor.next()) if (cursor.len in 1..4) fields[cursor.tag] = cursor.asInt()
        return fields.takeIf { cursor.valid }
    }

    fun readChunk(body: ByteArray, id: Int, start: Int, size: Int, chunkSize: Int, destination: ByteArray): Int? {
        if (body.size <= CHUNK_HEADER_BYTES || (body[0].toInt() and 255) != id) return null
        val offset = ByteBuffer.wrap(body, 1, 4).int
        val index = body[5].toInt() and 255
        val relative = index * chunkSize
        if (relative >= size || offset != start + relative) return null
        val length = minOf(size - relative, chunkSize)
        if (body.size - CHUNK_HEADER_BYTES != length) return null
        body.copyInto(destination, offset, CHUNK_HEADER_BYTES)
        return index
    }

    fun parseScores(file: ByteArray): List<StressReading>? {
        if (file.isEmpty()) return emptyList()
        if (file.size < HEADER_BYTES) return null
        val data = ByteBuffer.wrap(file)
        val payloadSize = data.getLong(0)
        val version = data.getShort(10).toInt()
        if (version != 3 || payloadSize !in 0L..(file.size - HEADER_BYTES).toLong() ||
            payloadSize % RECORD_BYTES != 0L
        ) return null
        return buildList {
            for (offset in HEADER_BYTES until HEADER_BYTES + payloadSize.toInt() step RECORD_BYTES) {
                val start = data.getInt(offset).toLong() and 0xFFFFFFFFL
                val end = data.getInt(offset + 4).toLong() and 0xFFFFFFFFL
                val score = data.get(offset + 12).toInt() and 255
                if (start in 1L..end && score in 1..100) add(StressReading(end, score))
            }
        }
    }
}

internal class StressFileDownloader(
    private val transport: BandTransport,
    private val report: (String) -> Unit = {}
) {
    suspend fun read(startSec: Long, endSec: Long): List<StressReading>? = coroutineScope {
        val opened = transport.request(StressFileProtocol.open(startSec, endSec), timeoutMs = 5_000)
        val info = StressFileProtocol.parseFileInfo(opened)
        report("STRESS_FILE_OPEN status=${opened?.errorCode} size=${info?.size}")
        if (info == null) return@coroutineScope null
        var received = false
        try {
            if (info.size == 0) {
                received = true
                return@coroutineScope emptyList()
            }
            val parameters = transport.request(StressFileProtocol.negotiate(info.id), timeoutMs = 5_000)
            val transfer = StressFileProtocol.parseTransferInfo(parameters, info.id)
            report("STRESS_FILE_NEGOTIATE status=${parameters?.errorCode} transfer=$transfer")
            if (transfer == null) return@coroutineScope null
            val file = readFile(info, transfer)
            report("STRESS_FILE_TRANSFER bytes=${file?.size}")
            if (file == null) return@coroutineScope null
            received = true
            val readings = StressFileProtocol.parseScores(file)
            if (readings == null && file.size >= 12) {
                val header = ByteBuffer.wrap(file)
                report("STRESS_FILE_FORMAT version=${header.getShort(10)} payloadSize=${header.getLong(0)}")
            }
            readings
        } finally {
            withContext(NonCancellable) {
                transport.sendNoReply(StressFileProtocol.close(info.id, received))
            }
        }
    }

    private suspend fun readFile(
        info: StressFileProtocol.FileInfo,
        transfer: StressFileProtocol.TransferInfo
    ): ByteArray? = coroutineScope {
        val incoming = Channel<ByteArray>(256)
        val listener = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incomingPackets.collect { packet ->
                if (packet.serviceId == StressFileProtocol.SERVICE &&
                    packet.commandId == StressFileProtocol.DATA && !packet.isEncrypted
                ) incoming.send(packet.body)
            }
        }
        try {
            withTimeoutOrNull(35_000) {
                val file = ByteArray(info.size)
                for (start in file.indices step transfer.windowSize) {
                    val size = minOf(transfer.windowSize, file.size - start)
                    val count = (size - 1) / transfer.chunkSize + 1
                    val indices = mutableSetOf<Int>()
                    for (attempt in 1..2) {
                        if (!transport.sendNoReply(StressFileProtocol.readRange(info.id, start, size))) return@withTimeoutOrNull null
                        val complete = withTimeoutOrNull(4_000) {
                            while (indices.size < count) {
                                StressFileProtocol.readChunk(incoming.receive(), info.id, start, size, transfer.chunkSize, file)
                                    ?.let(indices::add)
                            }
                            true
                        }
                        if (complete == true) break
                    }
                    if (indices.size != count) {
                        report("STRESS_FILE_WINDOW received=${indices.size} expected=$count start=$start")
                        return@withTimeoutOrNull null
                    }
                }
                file
            }
        } finally {
            listener.cancel()
            incoming.cancel()
        }
    }
}
