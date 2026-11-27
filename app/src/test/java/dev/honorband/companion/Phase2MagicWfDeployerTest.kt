package dev.honorband.companion

import dev.honorband.companion.ble.BandTransport
import dev.honorband.companion.ble.MbbPacket
import dev.honorband.companion.ble.TlvBuilder
import dev.honorband.companion.ble.protocol.BgEntry
import dev.honorband.companion.ble.protocol.CommonUploadEngine
import dev.honorband.companion.ble.protocol.MagicDeployResult
import dev.honorband.companion.ble.protocol.MagicWatchFaceDeployer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

class Phase2MagicWfDeployerTest {
    @Test
    fun deployUploadsContainerAndActivatesPhotoHost() = runTest(timeout = 10.seconds) {
        val transport = FakeBandTransport()
        val logs = mutableListOf<String>()
        val deployer = MagicWatchFaceDeployer(transport, CommonUploadEngine(transport)) { logs.add(it) }
        val file = ByteArray(700) { (it * 31).toByte() }
        val oldEntry = BgEntry(3, "old")
        val newEntry = BgEntry(4, SLOT_NAME)

        transport.expectRequest(QUERY_SLOTS, slots(20, oldEntry))
        transport.expectRequest(ENTER_WATCH_MODE, packet(0x27, 0x10, SUCCESS))
        transport.expectRequest(
            APPEND_SLOT,
            packet(0x27, 0x13, SUCCESS) { putByte(0x02, 1) },
            event = packet(0x28, 0x01) {
                putUtf8(0x01, SLOT_NAME)
                putByte(0x02, 0x0D)
            }
        )
        transport.expectRequest(
            hex("28 02 01 03 6E 65 77 02 04 00 00 02 BC 03 01 0D 0A 00"),
            packet(0x28, 0x02, SUCCESS) { putByte(0x04, FILE_ID) },
            event = packet(0x28, 0x03) {
                putByte(0x01, FILE_ID)
                putByte(0x02, 3)
            }
        )
        transport.expectWrite(
            hex("28 03 01 01 07 03 20") + MessageDigest.getInstance("SHA-256").digest(file),
            event = packet(0x28, 0x04) {
                putByte(0x01, FILE_ID)
                putU16BE(0x05, 424)
            }
        )
        transport.expectWrite(
            hex("28 04 7F 04 00 01 86 A0 01 01 07 02 00"),
            event = packet(0x28, 0x05) {
                putByte(0x01, FILE_ID)
                putU32BE(0x02, 0)
                putU32BE(0x03, file.size.toLong())
            }
        )
        transport.expectWrite(hex("28 06 07 00 00 00 00 00") + file.copyOfRange(0, 424))
        transport.expectWrite(
            hex("28 06 07 01 00 00 01 A8") + file.copyOfRange(424, file.size),
            event = packet(0x28, 0x07) {
                putByte(0x01, FILE_ID)
                putByte(0x02, 1)
            }
        )
        transport.expectWrite(hex("28 07 7F 04 00 01 86 A0 01 01 07"))
        transport.expectRequest(QUERY_SLOTS, slots(20, oldEntry, newEntry))
        transport.expectRequest(hex("27 02 81 00 06 01 01"), packet(0x27, 0x02) {
            putContainer(0x81) {
                putContainer(0x82) {
                    putUtf8(0x03, "face")
                    putUtf8(0x04, "1.0")
                    putByte(0x05, 0x01)
                }
                putContainer(0x82) {
                    putUtf8(0x03, "photo")
                    putUtf8(0x04, "2.4")
                    putByte(0x05, 0x22)
                }
            }
        })
        transport.expectRequest(
            hex("27 03 01 05 70 68 6F 74 6F 02 03 32 2E 34 03 01 01 04 00"),
            packet(0x27, 0x03, SUCCESS)
        )

        val result = deployer.deploy(SLOT_NAME, file, activatePhotoHost = true)

        assertEquals(MagicDeployResult(true, SLOT_NAME, FILE_ID, 1, 2, 2, true), result)
        assertEquals(listOf("MAGIC_WF_DEPLOY_OK fileId=7 windows=1 chunks=2 slots=2"), logs)
        transport.assertComplete()
    }

    @Test
    fun deployRejectsNewSlotWhenBandIsFull() = runTest {
        val transport = FakeBandTransport()
        val deployer = MagicWatchFaceDeployer(transport, CommonUploadEngine(transport)) {}
        transport.expectRequest(QUERY_SLOTS, slots(1, BgEntry(3, "old")))

        val result = deployer.deploy(SLOT_NAME, byteArrayOf(1))

        assertFalse(result.ok)
        assertEquals("MagicWF slots full (1)", result.errorReason)
        transport.assertComplete()
    }

    @Test
    fun deleteSlotRenumbersRemainingEntries() = runTest {
        val transport = FakeBandTransport()
        val logs = mutableListOf<String>()
        val deployer = MagicWatchFaceDeployer(transport, CommonUploadEngine(transport)) { logs.add(it) }
        transport.expectRequest(QUERY_SLOTS, slots(20, BgEntry(4, "old"), BgEntry(7, "drop"), BgEntry(9, SLOT_NAME)))
        transport.expectRequest(
            hex("27 13 01 01 02 83 14 84 08 05 01 00 06 03 6F 6C 64 84 08 05 01 01 06 03 6E 65 77"),
            packet(0x27, 0x13, SUCCESS) { putByte(0x02, 0) }
        )

        assertTrue(deployer.deleteSlot("drop"))

        assertEquals(listOf("MAGIC_WF_SLOT_DELETED count=2"), logs)
        transport.assertComplete()
    }

    @Test
    fun deployRejectsExplicitZeroTransferCount() = runTest {
        val transport = FakeBandTransport()
        val logs = mutableListOf<String>()
        val deployer = MagicWatchFaceDeployer(transport, CommonUploadEngine(transport)) { logs.add(it) }
        transport.expectRequest(QUERY_SLOTS, slots(20, BgEntry(3, "old")))
        transport.expectRequest(ENTER_WATCH_MODE, packet(0x27, 0x10, SUCCESS))
        transport.expectRequest(APPEND_SLOT, packet(0x27, 0x13, SUCCESS) { putByte(0x02, 0) })

        val result = deployer.deploy(SLOT_NAME, byteArrayOf(1))

        assertFalse(result.ok)
        assertEquals("Upload trigger failed", result.errorReason)
        assertEquals(listOf("MAGIC_WF_TRANSFER_SKIPPED count=0"), logs)
        transport.assertComplete()
    }

    private class FakeBandTransport : BandTransport {
        private data class Exchange(val payload: ByteArray, val reply: MbbPacket?, val event: MbbPacket?)

        private val incoming = MutableSharedFlow<MbbPacket>()
        private val exchanges = ArrayDeque<Exchange>()
        override val incomingPackets: SharedFlow<MbbPacket> = incoming

        override suspend fun ensureConnected(): Boolean = true

        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
            val exchange = consume(mbbPayload)
            assertNotNull("Expected a write without a reply", exchange.reply)
            return exchange.reply
        }

        override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
            val exchange = consume(mbbPayload)
            assertNull("Expected a request with a reply", exchange.reply)
            return true
        }

        private suspend fun consume(payload: ByteArray): Exchange {
            assertTrue("Unexpected packet", exchanges.isNotEmpty())
            val exchange = exchanges.removeFirst()
            assertArrayEquals(exchange.payload, payload)
            exchange.event?.let { incoming.emit(it) }
            return exchange
        }

        fun expectRequest(payload: ByteArray, reply: MbbPacket, event: MbbPacket? = null) {
            exchanges.addLast(Exchange(payload, reply, event))
        }

        fun expectWrite(payload: ByteArray, event: MbbPacket? = null) {
            exchanges.addLast(Exchange(payload, null, event))
        }

        fun assertComplete() = assertTrue("Missing expected packets", exchanges.isEmpty())
    }

    private companion object {
        const val SLOT_NAME = "new"
        const val FILE_ID = 7
        const val SUCCESS = 100000L
        val QUERY_SLOTS = hex("27 12 01 00")
        val ENTER_WATCH_MODE = hex("27 10 01 01 01")
        val APPEND_SLOT = hex("27 13 01 01 02 83 14 84 08 05 01 03 06 03 6F 6C 64 84 08 05 01 04 06 03 6E 65 77")

        fun hex(value: String): ByteArray = value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

        fun packet(service: Int, command: Int, status: Long = -1L, fields: TlvBuilder.() -> Unit = {}): MbbPacket {
            val body = TlvBuilder().apply {
                fields()
                if (status >= 0) putU32BE(0x7F, status)
            }.toByteArray()
            return MbbPacket(service, command, body, false, status)
        }

        fun slots(maxBg: Int, vararg entries: BgEntry): MbbPacket = packet(0x27, 0x12) {
            putByte(0x01, maxBg)
            putContainer(0x82) {
                for (entry in entries) {
                    putContainer(0x83) {
                        putByte(0x04, entry.index)
                        putUtf8(0x05, entry.name)
                    }
                }
            }
        }
    }
}
