package com.thrall.band.ble.protocol

import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.TreeMap

sealed interface UploadProgress {
    data object Idle : UploadProgress
    data object WaitingRequest : UploadProgress
    data object Declaring : UploadProgress
    data class Uploading(val sentBytes: Long, val totalBytes: Long, val windowCount: Int) : UploadProgress
    data class Completed(val fileId: Int) : UploadProgress
    data class Failed(val reason: String) : UploadProgress
}

data class UploadResult(
    val ok: Boolean,
    val fileId: Int = -1,
    val windows: Int = 0,
    val chunksSent: Int = 0,
    val errorReason: String? = null
)

class CommonUploadEngine(private val transport: BandTransport) {
    companion object {
        const val FILE_TYPE_HWT = 0x01
        const val FILE_TYPE_IMAGE_WF = 0x03
        const val FILE_TYPE_MAGIC_WF = 0x0D
        const val FILE_TYPE_SCHEDULE = 0x0F

        private const val SERVICE = 0x28
        private const val DEFAULT_BLOCK_BYTES = 256
        private const val CHUNK_HEADER_SIZE = 8
        private const val REQUEST_TIMEOUT_MS = 5_000L
        private const val EVENT_TIMEOUT_MS = 15_000L

        /**
         * A present bitmap covers only its represented blocks. Bit 0 of the first
         * byte corresponds to the first block in the requested window.
         */
        fun buildWindowPackets(
            fileId: Int,
            fileBytes: ByteArray,
            offset: Long,
            requestedBytes: Long,
            blockBytes: Int,
            bitmap: ByteArray? = null
        ): List<ByteArray> {
            if (fileId !in 0..0xFF || blockBytes <= 0 || offset < 0 ||
                offset >= fileBytes.size || requestedBytes <= 0
            ) return emptyList()

            val windowBytes = minOf(requestedBytes, fileBytes.size - offset)
            val end = (offset + windowBytes).toInt()
            val blocks = (windowBytes - 1) / blockBytes + 1
            val coveredBlocks = if (bitmap == null) blocks else minOf(blocks, bitmap.size * 8L)
            return buildList {
                for (index in 0 until coveredBlocks.toInt()) {
                    val mask = 1 shl (index and 7)
                    if (bitmap != null && (bitmap[index ushr 3].toInt() and mask) != 0) continue
                    val start = offset.toInt() + index * blockBytes
                    val size = minOf(blockBytes, end - start)
                    val packet = ByteArray(CHUNK_HEADER_SIZE + size)
                    packet[0] = SERVICE.toByte()
                    packet[1] = 0x06
                    packet[2] = fileId.toByte()
                    packet[3] = index.toByte()
                    packet[4] = (start ushr 24).toByte()
                    packet[5] = (start ushr 16).toByte()
                    packet[6] = (start ushr 8).toByte()
                    packet[7] = start.toByte()
                    fileBytes.copyInto(packet, CHUNK_HEADER_SIZE, start, start + size)
                    add(packet)
                }
            }
        }
    }

    private val uploadMutex = Mutex()
    private val _progress = MutableStateFlow<UploadProgress>(UploadProgress.Idle)
    val progress: StateFlow<UploadProgress> = _progress.asStateFlow()

    suspend fun uploadFile(
        fileName: String,
        fileBytes: ByteArray,
        fileType: Int,
        waitFor2801TimeoutMs: Long = REQUEST_TIMEOUT_MS,
        watchFaceId: String? = null,
        watchFaceVersion: String? = null
    ): UploadResult = prepareAndUpload(
        fileName, fileBytes, fileType, waitFor2801TimeoutMs, watchFaceId, watchFaceVersion, null
    )

    suspend fun awaitAndUploadAfterTrigger(
        fileName: String,
        fileBytes: ByteArray,
        fileType: Int,
        watchFaceId: String? = null,
        watchFaceVersion: String? = null,
        trigger: suspend () -> Boolean
    ): UploadResult = prepareAndUpload(
        fileName, fileBytes, fileType, REQUEST_TIMEOUT_MS, watchFaceId, watchFaceVersion, trigger
    )

    private suspend fun prepareAndUpload(
        fileName: String,
        fileBytes: ByteArray,
        fileType: Int,
        waitFor2801TimeoutMs: Long,
        watchFaceId: String?,
        watchFaceVersion: String?,
        trigger: (suspend () -> Boolean)?
    ): UploadResult = uploadMutex.withLock {
        coroutineScope {
            val incoming = Channel<MbbPacket>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                transport.incomingPackets.collect { packet ->
                    if (packet.serviceId == SERVICE && packet.commandId in 0x01..0x08 &&
                        packet.commandId != 0x02 && packet.commandId != 0x06 && !packet.isEncrypted
                    ) {
                        incoming.trySend(packet)
                    }
                }
            }
            var fileId = -1
            var windows = 0
            var chunksSent = 0
            var completed = false
            fun failed(reason: String): UploadResult {
                _progress.value = UploadProgress.Failed(reason)
                return UploadResult(false, fileId, windows, chunksSent, reason)
            }
            try {
                if (fileName.isEmpty() || fileType !in 0..0xFF) {
                    return@coroutineScope failed("Invalid upload declaration")
                }
                _progress.value = UploadProgress.WaitingRequest
                if (!transport.ensureConnected()) return@coroutineScope failed("Connection unavailable")
                if (trigger != null && !trigger()) return@coroutineScope failed("Upload trigger failed")
                if (waitFor2801TimeoutMs > 0L) {
                    awaitFileRequest(incoming, fileName, fileType, waitFor2801TimeoutMs)
                }

                _progress.value = UploadProgress.Declaring
                val declaration = TlvCodec.buildMessage(SERVICE, 0x02) {
                    putUtf8(0x01, fileName)
                    putU32BE(0x02, fileBytes.size.toLong())
                    putByte(0x03, fileType)
                    if (watchFaceId != null) putUtf8(0x05, watchFaceId)
                    if (watchFaceVersion != null) putUtf8(0x06, watchFaceVersion)
                    putEmpty(0x0A)
                }
                val reply = transport.request(declaration)
                    ?: return@coroutineScope failed("28 02 reply unavailable")
                if (reply.isEncrypted || reply.serviceId != SERVICE || reply.commandId != 0x02) {
                    return@coroutineScope failed("Unexpected 28 02 reply")
                }
                fileId = readFields(reply.body)?.byte(0x04) ?: -1
                val declareStatus = reply.status()
                if (declareStatus >= 0 && declareStatus != SettingProtocol.STATUS_SUCCESS) {
                    return@coroutineScope failed("28 02 status $declareStatus")
                }
                if (fileId < 0) return@coroutineScope failed("28 02 file ID missing")

                val sent = SentRanges()
                val total = fileBytes.size.toLong()
                var blockBytes = DEFAULT_BLOCK_BYTES
                var sha256: ByteArray? = null
                _progress.value = UploadProgress.Uploading(0, total, windows)
                while (!completed) {
                    val event = awaitUploadEvent(incoming, fileId)
                        ?: return@coroutineScope failed("Upload event timed out")
                    val (packet, fields) = event
                    val status = packet.status()
                    if (packet.commandId == 0x08) return@coroutineScope failed("28 08 status $status")
                    if (status >= 0 && status != SettingProtocol.STATUS_SUCCESS) {
                        return@coroutineScope failed("28 upload status $status")
                    }
                    when (packet.commandId) {
                        0x03 -> {
                            val digest = if (fields.byte(0x02) == 3) {
                                sha256 ?: withContext(Dispatchers.Default) {
                                    MessageDigest.getInstance("SHA-256").digest(fileBytes)
                                }.also { sha256 = it }
                            } else {
                                null
                            }
                            val response = TlvCodec.buildMessage(SERVICE, 0x03) {
                                putByte(0x01, fileId)
                                if (digest != null) putBytes(0x03, digest) else putEmpty(0x03)
                            }
                            if (!transport.sendNoReply(response)) return@coroutineScope failed("28 03 write failed")
                        }
                        0x04 -> {
                            blockBytes = fields.number(0x05, 2..2)?.toInt()?.takeIf { it > 0 } ?: DEFAULT_BLOCK_BYTES
                            val ack = TlvCodec.buildMessage(SERVICE, 0x04) {
                                putU32BE(0x7F, SettingProtocol.STATUS_SUCCESS)
                                putByte(0x01, fileId)
                                putEmpty(0x02)
                            }
                            if (!transport.sendNoReply(ack)) return@coroutineScope failed("28 04 write failed")
                        }
                        0x05 -> {
                            val offset = fields.number(0x02, 1..4)
                            val requestedBytes = fields.number(0x03, 1..4)
                            if (offset == null || requestedBytes == null || offset > total) {
                                return@coroutineScope failed("Invalid 28 05 window")
                            }
                            val chunks = withContext(Dispatchers.Default) {
                                buildWindowPackets(fileId, fileBytes, offset, requestedBytes, blockBytes, fields[0x04])
                            }
                            windows++
                            _progress.value = UploadProgress.Uploading(sent.size, total, windows)
                            for (chunk in chunks) {
                                if (!transport.sendNoReply(chunk)) return@coroutineScope failed("28 06 write failed")
                                chunksSent++
                                val chunkOffset = TlvCodec.readUnsignedBE(chunk, 4, 4)
                                sent.add(chunkOffset, chunk.size - CHUNK_HEADER_SIZE)
                                _progress.value = UploadProgress.Uploading(sent.size, total, windows)
                            }
                        }
                        0x07 -> {
                            val ack = TlvCodec.buildMessage(SERVICE, 0x07) {
                                putU32BE(0x7F, SettingProtocol.STATUS_SUCCESS)
                                putByte(0x01, fileId)
                            }
                            if (!transport.sendNoReply(ack)) return@coroutineScope failed("28 07 write failed")
                            if (fields.byte(0x02) != 1) return@coroutineScope failed("28 07 transfer failed")
                            completed = true
                        }
                    }
                }
                _progress.value = UploadProgress.Completed(fileId)
                UploadResult(true, fileId, windows, chunksSent)
            } catch (cancelled: CancellationException) {
                failed("Upload cancelled")
                throw cancelled
            } catch (_: Exception) {
                return@coroutineScope failed("Upload interrupted")
            } finally {
                collector.cancel()
                incoming.cancel()
                if (fileId >= 0 && !completed) cancelTransfer(fileId, fileName)
            }
        }
    }

    private suspend fun awaitFileRequest(
        incoming: Channel<MbbPacket>,
        fileName: String,
        fileType: Int,
        timeoutMs: Long
    ) {
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val packet = incoming.receive()
                if (packet.commandId != 0x01) continue
                val fields = readFields(packet.body) ?: continue
                val name = fields[0x01]?.toString(Charsets.UTF_8).orEmpty()
                val type = fields.byte(0x02)
                if ((name.isEmpty() || name == fileName) && (type == null || type == fileType)) {
                    return@withTimeoutOrNull
                }
            }
        }
    }

    private suspend fun awaitUploadEvent(
        incoming: Channel<MbbPacket>,
        fileId: Int
    ): Pair<MbbPacket, Map<Int, ByteArray>>? = withTimeoutOrNull(EVENT_TIMEOUT_MS) {
        var event: Pair<MbbPacket, Map<Int, ByteArray>>? = null
        while (event == null) {
            val packet = incoming.receive()
            if (packet.commandId == 0x01) continue
            val fields = readFields(packet.body) ?: continue
            val eventFileId = fields.byte(0x01)
            if (eventFileId == fileId || (packet.commandId == 0x08 && eventFileId == null)) {
                event = packet to fields
            }
        }
        event
    }

    private suspend fun cancelTransfer(fileId: Int, fileName: String) = withContext(NonCancellable) {
        val cancel = TlvCodec.buildMessage(SERVICE, 0x09) {
            putByte(0x01, fileId)
            putUtf8(0x02, fileName)
        }
        try {
            withTimeoutOrNull(REQUEST_TIMEOUT_MS) { transport.sendNoReply(cancel) }
        } catch (_: Exception) {
            // Keep the original failure or cancellation when cleanup cannot reach the band.
        }
    }

    private fun readFields(body: ByteArray): Map<Int, ByteArray>? {
        val cursor = TlvCursor(body)
        val fields = mutableMapOf<Int, ByteArray>()
        while (cursor.next()) fields[cursor.tag] = cursor.copyValue()
        return fields.takeIf { cursor.valid }
    }

    private fun Map<Int, ByteArray>.number(tag: Int, widths: IntRange): Long? {
        val value = get(tag) ?: return null
        return if (value.size in widths) TlvCodec.readUnsignedBE(value, 0, value.size) else null
    }

    private fun Map<Int, ByteArray>.byte(tag: Int): Int? = number(tag, 1..1)?.toInt()

    private fun MbbPacket.status(): Long = if (errorCode >= 0) errorCode else TlvCodec.readStatus7F(body)

    private class SentRanges {
        private val ranges = TreeMap<Long, Long>()
        var size = 0L
            private set

        fun add(offset: Long, length: Int) {
            var start = offset
            var end = offset + length
            val previous = ranges.floorEntry(start)
            if (previous != null && previous.value >= start) start = previous.key
            while (true) {
                val next = ranges.ceilingEntry(start) ?: break
                if (next.key > end) break
                end = maxOf(end, next.value)
                size -= next.value - next.key
                ranges.remove(next.key)
            }
            ranges[start] = end
            size += end - start
        }
    }
}
