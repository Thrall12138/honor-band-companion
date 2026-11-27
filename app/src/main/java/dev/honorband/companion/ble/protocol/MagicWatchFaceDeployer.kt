package dev.honorband.companion.ble.protocol

import android.util.Log
import dev.honorband.companion.ble.BandTransport
import dev.honorband.companion.ble.MbbPacket
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class MagicDeployResult(
    val ok: Boolean,
    val slotName: String,
    val fileId: Int = -1,
    val windows: Int = 0,
    val chunksSent: Int = 0,
    val totalSlotsOnBand: Int = 0,
    val activatedPhotoHost: Boolean = false,
    val errorReason: String? = null
)

class MagicWatchFaceDeployer internal constructor(
    private val transport: BandTransport,
    private val uploadEngine: CommonUploadEngine,
    private val logInfo: (String) -> Unit
) {
    constructor(transport: BandTransport, uploadEngine: CommonUploadEngine) : this(
        transport, uploadEngine, { Log.i("BandCompanion", it) }
    )

    private val slotWriteMutex = Mutex()

    suspend fun querySlots(): MagicWfInfoParsed? =
        requestReadable(WatchFaceProtocol.buildMagicWfInfoRequest())?.let {
            WatchFaceProtocol.parseMagicWfInfo(it.body)
        }

    suspend fun deploy(
        slotName: String,
        containerBytes: ByteArray,
        activatePhotoHost: Boolean = true
    ): MagicDeployResult = slotWriteMutex.withLock {
        fun failed(reason: String) = MagicDeployResult(false, slotName, errorReason = reason)

        if (slotName.isBlank()) return@withLock failed("Slot name is blank")
        if (containerBytes.isEmpty()) return@withLock failed("Container is empty")
        if (!transport.ensureConnected()) return@withLock failed("Connection unavailable")

        val current = querySlots() ?: return@withLock failed("Unable to read 27 12 slots")
        val updatedEntries = if (current.entries.any { it.name == slotName }) {
            current.entries
        } else {
            if (current.entries.size >= current.maxBg) {
                return@withLock failed("MagicWF slots full (${current.maxBg})")
            }
            val nextIndex = (current.entries.maxOfOrNull { it.index } ?: -1) + 1
            if (nextIndex < 256) {
                current.entries + BgEntry(nextIndex, slotName)
            } else {
                current.entries.mapIndexed { index, entry -> BgEntry(index, entry.name) } +
                    BgEntry(current.entries.size, slotName)
            }
        }

        if (requestReadable(WatchFaceProtocol.buildSetWatchModeRequest(1)) == null) {
            return@withLock failed("Unable to enter watch mode 1")
        }

        val uploadResult = uploadEngine.awaitAndUploadAfterTrigger(
            fileName = slotName,
            fileBytes = containerBytes,
            fileType = CommonUploadEngine.FILE_TYPE_MAGIC_WF
        ) {
            val reply = requestReadable(WatchFaceProtocol.buildSetMagicWfInfoRequest(updatedEntries))
                ?: return@awaitAndUploadAfterTrigger false
            // Zero means the band will skip the transfer. A missing count can still be followed by 28 01.
            val transferNum = WatchFaceProtocol.parseSetMagicTransferNum(reply.body)
            if (transferNum == 0) logInfo("MAGIC_WF_TRANSFER_SKIPPED count=0")
            transferNum != 0
        }
        if (!uploadResult.ok) {
            return@withLock MagicDeployResult(
                ok = false,
                slotName = slotName,
                fileId = uploadResult.fileId,
                windows = uploadResult.windows,
                chunksSent = uploadResult.chunksSent,
                errorReason = uploadResult.errorReason ?: "Upload failed"
            )
        }

        val confirmedCount = querySlots()?.entries?.size ?: updatedEntries.size
        val activated = activatePhotoHost && activatePhotoHostFace()
        logInfo(
            "MAGIC_WF_DEPLOY_OK fileId=${uploadResult.fileId} windows=${uploadResult.windows} " +
                "chunks=${uploadResult.chunksSent} slots=$confirmedCount"
        )
        MagicDeployResult(
            ok = true,
            slotName = slotName,
            fileId = uploadResult.fileId,
            windows = uploadResult.windows,
            chunksSent = uploadResult.chunksSent,
            totalSlotsOnBand = confirmedCount,
            activatedPhotoHost = activated
        )
    }

    suspend fun deleteSlot(slotName: String): Boolean = slotWriteMutex.withLock {
        if (!transport.ensureConnected()) return@withLock false
        val current = querySlots() ?: return@withLock false
        if (current.entries.none { it.name == slotName }) return@withLock false

        val remaining = current.entries.filter { it.name != slotName }
            .mapIndexed { index, entry -> BgEntry(index, entry.name) }
        if (requestReadable(WatchFaceProtocol.buildSetMagicWfInfoRequest(remaining)) == null) {
            return@withLock false
        }
        logInfo("MAGIC_WF_SLOT_DELETED count=${remaining.size}")
        true
    }

    private suspend fun activatePhotoHostFace(): Boolean {
        val reply = requestReadable(WatchFaceProtocol.buildWatchFaceListRequest()) ?: return false
        val faces = WatchFaceProtocol.parseWatchFaceList(reply.body)
        if (faces.firstOrNull { it.isCurrent }?.isPhotoHost == true) return true
        val photoHost = faces.firstOrNull { it.isPhotoHost } ?: return false
        return requestReadable(WatchFaceProtocol.buildApplyWatchFaceRequest(photoHost.id, photoHost.version, 1)) != null
    }

    private suspend fun requestReadable(request: ByteArray): MbbPacket? =
        transport.request(request)?.takeIf {
            !it.isEncrypted && (it.errorCode < 0 || it.errorCode == SettingProtocol.STATUS_SUCCESS)
        }
}
