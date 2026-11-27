package com.thrall.band

import com.thrall.band.ble.BandMusicController
import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.BandWeatherPusher
import com.thrall.band.ble.IncomingNotification
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.MediaPlaybackSnapshot
import com.thrall.band.ble.NotificationFilterConfig
import com.thrall.band.ble.NotificationForwarder
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.WeatherDraft
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.MusicControlEventParsed
import com.thrall.band.ble.protocol.SettingProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Phase3DailyToolsTest {
    @Test
    fun notificationFiltersBeforeConnecting() = runTest {
        val transport = FakeBandTransport()
        var config = NotificationFilterConfig()
        val forwarder = NotificationForwarder(transport, SELF_PACKAGE, { config }) {}

        assertNull(forwarder.onNotificationPosted(notification))
        config = config.copy(enabled = true)
        assertNull(forwarder.onNotificationPosted(notification.copy(isOngoing = true)))
        assertNull(forwarder.onNotificationPosted(notification.copy(packageName = SELF_PACKAGE)))
        val unlisted = notification.copy(packageName = "example.unlisted")
        assertNull(forwarder.onNotificationPosted(unlisted))
        assertNull(forwarder.onNotificationPosted(notification.copy(title = " ", contact = null, content = "")))
        assertEquals(0, transport.connectionChecks)
        assertTrue(transport.writes.isEmpty())

        config = config.copy(allowAllApps = true)
        assertNull(forwarder.onNotificationPosted(notification.copy(packageName = SELF_PACKAGE)))
        requireNotNull(forwarder.onNotificationPosted(unlisted))
        val push = transport.writes.single()
        assertEquals(unlisted.packageName, push.fields(0x02, 0x01).getValue(0x11).toString(Charsets.UTF_8))
    }

    @Test
    fun allowlistedNotificationUpdateAndRemovalUseTheSameId() = runTest {
        val transport = FakeBandTransport()
        val logs = mutableListOf<String>()
        val forwarder = NotificationForwarder(
            transport, SELF_PACKAGE, { NotificationFilterConfig(enabled = true, vibrate = false) }, logs::add
        )

        val id = requireNotNull(forwarder.onNotificationPosted(notification))
        assertTrue(id in 1..65534)
        assertEquals(id, forwarder.onNotificationPosted(notification.copy(content = "Updated message")))
        assertTrue(forwarder.onNotificationRemoved(notification.key))
        assertFalse(forwarder.onNotificationRemoved(notification.key))

        val (first, update, delete) = transport.writes
        for (write in listOf(first, update)) {
            val fields = write.fields(0x02, 0x01)
            assertEquals(id.toLong(), fields.number(0x01))
            assertEquals(id.toLong(), fields.number(0x13))
            assertEquals(0x7FL, fields.number(0x02))
            assertEquals(0L, fields.number(0x03))
            assertEquals(notification.packageName, fields.getValue(0x11).toString(Charsets.UTF_8))
        }
        assertNotificationDelete(delete, id)
        assertTrue(transport.writes.all { it.expectsReply })
        assertEquals(listOf("NOTIF_FORWARD_OK", "NOTIF_FORWARD_OK", "NOTIF_DELETE_OK"), logs)
    }

    @Test
    fun notificationRemovalWaitsForInFlightPost() = runTest {
        val transport = FakeBandTransport()
        val finishPost = CompletableDeferred<Unit>()
        transport.replyFor = { service, command ->
            if (command == 0x01) finishPost.await()
            successReply(service, command)
        }
        val forwarder = NotificationForwarder(transport, SELF_PACKAGE, { NotificationFilterConfig(enabled = true) }) {}

        val post = async { forwarder.onNotificationPosted(notification) }
        runCurrent()
        val remove = async { forwarder.onNotificationRemoved(notification.key) }
        runCurrent()
        assertEquals(1, transport.writes.size)
        finishPost.complete(Unit)

        assertTrue(remove.await())
        assertNotificationDelete(transport.writes.last(), requireNotNull(post.await()))
    }

    @Test
    fun testNotificationsUseFreshIdsAndCanBeRecalledWhenForwardingIsDisabled() = runTest {
        val transport = FakeBandTransport()
        transport.replyFor = { service, command ->
            MbbPacket(service, command, byteArrayOf(), isEncrypted = false, errorCode = -1L)
        }
        val logs = mutableListOf<String>()
        val forwarder = NotificationForwarder(transport, SELF_PACKAGE, { NotificationFilterConfig() }, logs::add)

        val first = requireNotNull(forwarder.sendTestNotification(vibrate = true))
        val second = requireNotNull(forwarder.sendTestNotification(vibrate = false))
        assertNotEquals(first, second)
        assertTrue(forwarder.recallTestNotification(first))
        assertTrue(forwarder.recallTestNotification(second))

        assertArrayEquals(
            DailyToolsProtocol.buildNotificationPush(
                msgId = first,
                messageType = 0x7F,
                vibrate = true,
                title = "环",
                contact = "本地通知测试",
                content = "手机与手环连接正常，可随时撤回",
                sourcePackage = SELF_PACKAGE
            ),
            transport.writes[0].payload
        )
        assertEquals(0L, transport.writes[1].fields(0x02, 0x01).number(0x03))
        assertNotificationDelete(transport.writes[2], first)
        assertNotificationDelete(transport.writes[3], second)
        assertEquals(
            listOf("TEST_NOTIF_PUSH_OK", "TEST_NOTIF_PUSH_OK", "TEST_NOTIF_DELETE_OK ok=true", "TEST_NOTIF_DELETE_OK ok=true"),
            logs
        )
    }

    @Test
    fun notificationPushRequiresConnectionAndReadableSuccess() = runTest {
        val transport = FakeBandTransport()
        val logs = mutableListOf<String>()
        val forwarder = NotificationForwarder(
            transport, SELF_PACKAGE, { NotificationFilterConfig(enabled = true) }, logs::add
        )

        transport.connected = false
        assertNull(forwarder.onNotificationPosted(notification))
        assertTrue(transport.writes.isEmpty())

        transport.connected = true
        transport.replyFor = { _, _ -> null }
        assertNull(forwarder.onNotificationPosted(notification))
        transport.replyFor = { service, command -> successReply(service, command).copy(isEncrypted = true) }
        assertNull(forwarder.onNotificationPosted(notification))
        transport.replyFor = { service, command -> successReply(service, command).copy(errorCode = 100003L) }
        assertNull(forwarder.onNotificationPosted(notification))
        assertTrue(logs.isEmpty())

        transport.replyFor = ::successReply
        val id = requireNotNull(forwarder.onNotificationPosted(notification))
        assertTrue(transport.writes.all { it.fields(0x02, 0x01).number(0x01) == id.toLong() })
    }

    @Test
    fun musicQueryPushesClampedSnapshotOrNoMusicStatusThroughOneCollector() = runTest {
        val transport = FakeBandTransport()
        var enabled = false
        var snapshot: MediaPlaybackSnapshot? = MediaPlaybackSnapshot("Artist", "Track", 8, 200, 101)
        val controller = BandMusicController(transport, { enabled }, { snapshot }, {}) {}
        controller.start(backgroundScope)
        controller.start(backgroundScope)

        transport.emit(0x25, 0x01) {}
        runCurrent()
        assertTrue(transport.writes.isEmpty())

        enabled = true
        transport.emit(0x25, 0x01, encrypted = true) {}
        transport.emit(0x02, 0x01) {}
        transport.emit(0x25, 0x01) {}
        runCurrent()
        val push = transport.writes.single()
        val fields = push.fields(0x25, 0x02)
        assertTrue(push.expectsReply)
        assertEquals("Artist", fields.getValue(0x01).toString(Charsets.UTF_8))
        assertEquals("Track", fields.getValue(0x02).toString(Charsets.UTF_8))
        assertEquals(listOf(3L, 100L, 100L), (0x03..0x05).map { fields.number(it) })

        snapshot = null
        transport.emit(0x25, 0x01) {}
        runCurrent()
        assertEquals(2, transport.writes.size)
        val noMusic = transport.writes.last()
        assertFalse(noMusic.expectsReply)
        assertEquals(136002L, noMusic.fields(0x25, 0x01).number(0x7F))
    }

    @Test
    fun musicControlsDispatchAckThenPushTheUpdatedSnapshot() = runTest {
        val transport = FakeBandTransport()
        val dispatched = mutableListOf<MusicControlEventParsed>()
        var snapshot = MediaPlaybackSnapshot("Artist", "Track", 3, 15, 4)
        val controller = BandMusicController(
            transport,
            { true },
            { snapshot },
            { event ->
                dispatched.add(event)
                snapshot = snapshot.copy(state = 2, curVol = event.vol ?: snapshot.curVol + 1)
            },
            {}
        )
        controller.start(backgroundScope)
        val controls = listOf(
            MusicControlEventParsed(2, null),
            MusicControlEventParsed(3, null),
            MusicControlEventParsed(4, null),
            MusicControlEventParsed(5, 10),
            MusicControlEventParsed(null, 7)
        )
        transport.emit(0x25, 0x03) { putEmpty(0x01) }
        for (event in controls) {
            transport.emit(0x25, 0x03) {
                event.op?.let { putByte(0x01, it) }
                event.vol?.let { putByte(0x02, it) }
            }
        }
        runCurrent()

        assertEquals(controls, dispatched)
        assertEquals(controls.size * 2, transport.writes.size)
        for ((index, volume) in listOf(5L, 6L, 7L, 10L, 7L).withIndex()) {
            val ack = transport.writes[index * 2]
            val push = transport.writes[index * 2 + 1]
            assertFalse(ack.expectsReply)
            assertEquals(SettingProtocol.STATUS_SUCCESS, ack.fields(0x25, 0x03).number(0x7F))
            assertTrue(push.expectsReply)
            val fields = push.fields(0x25, 0x02)
            assertEquals(2L, fields.number(0x03))
            assertEquals(volume, fields.number(0x05))
        }
    }

    @Test
    fun weatherSendsUnitBeforeSignedCelsiusTemperaturesForBothUnitSettings() = runTest {
        val transport = FakeBandTransport()
        val nowSec = 1_700_000_000L
        val draft = WeatherDraft(city = " ", currentC = -3, lowC = -99, highC = 88, pm25 = -1, aqi = 1234)

        assertTrue(BandWeatherPusher.pushWeather(transport, draft, nowSec))
        assertTrue(BandWeatherPusher.pushWeather(transport, draft.copy(fahrenheit = true), nowSec))
        assertEquals(4, transport.writes.size)
        assertTrue(transport.writes.all { it.expectsReply })
        for (unit in 0..1) {
            val unitFields = transport.writes[unit * 2].fields(0x0F, 0x05)
            val weather = transport.writes[unit * 2 + 1].fields(0x0F, 0x01)
            assertEquals(unit.toLong(), unitFields.number(0x01))
            assertEquals(unit.toLong(), weather.number(0x0A))
            assertArrayEquals(byteArrayOf(0xFD.toByte()), weather.getValue(0x09))
            val range = fields(weather.getValue(0x85))
            assertArrayEquals(byteArrayOf(-60), range.getValue(0x06))
            assertArrayEquals(byteArrayOf(60), range.getValue(0x07))
            assertEquals("北京", weather.getValue(0x08).toString(Charsets.UTF_8))
            assertEquals(0L, weather.number(0x04))
            assertEquals(999L, weather.number(0x0B))
            assertEquals(nowSec, weather.number(0x0C))
        }
    }

    @Test
    fun weatherStopsAfterFailedUnitChangeAndRejectsUnreadableWeatherReply() = runTest {
        val transport = FakeBandTransport()
        transport.replyFor = { service, command -> successReply(service, command).copy(errorCode = 100003L) }
        assertFalse(BandWeatherPusher.pushWeather(transport, WeatherDraft()))
        transport.writes.single().fields(0x0F, 0x05)

        transport.writes.clear()
        transport.replyFor = { service, command -> successReply(service, command).copy(isEncrypted = command == 0x01) }
        assertFalse(BandWeatherPusher.pushWeather(transport, WeatherDraft()))
        assertEquals(2, transport.writes.size)
    }

    @Test
    fun concurrentWeatherPushesKeepEachUnitChangeWithItsPayload() = runTest {
        val transport = FakeBandTransport()
        val finishUnitChange = CompletableDeferred<Unit>()
        transport.replyFor = { service, command ->
            if (command == 0x05) finishUnitChange.await()
            successReply(service, command)
        }

        val celsius = async { BandWeatherPusher.pushWeather(transport, WeatherDraft()) }
        runCurrent()
        val fahrenheit = async { BandWeatherPusher.pushWeather(transport, WeatherDraft(fahrenheit = true)) }
        runCurrent()
        assertEquals(1, transport.writes.size)
        finishUnitChange.complete(Unit)

        assertTrue(celsius.await())
        assertTrue(fahrenheit.await())
        assertEquals(4, transport.writes.size)
        for (unit in 0..1) {
            assertEquals(unit.toLong(), transport.writes[unit * 2].fields(0x0F, 0x05).number(0x01))
            assertEquals(unit.toLong(), transport.writes[unit * 2 + 1].fields(0x0F, 0x01).number(0x0A))
        }
    }

    private data class Write(val payload: ByteArray, val expectsReply: Boolean) {
        fun fields(service: Int, command: Int): Map<Int, ByteArray> {
            assertArrayEquals(byteArrayOf(service.toByte(), command.toByte()), payload.copyOfRange(0, 2))
            return fields(payload.copyOfRange(2, payload.size))
        }
    }

    private class FakeBandTransport : BandTransport {
        private val incoming = MutableSharedFlow<MbbPacket>()
        override val incomingPackets: SharedFlow<MbbPacket> = incoming
        val writes = mutableListOf<Write>()
        var connected = true
        var connectionChecks = 0
            private set
        var replyFor: suspend (Int, Int) -> MbbPacket? = { service, command -> successReply(service, command) }

        override suspend fun ensureConnected(): Boolean {
            connectionChecks++
            return connected
        }

        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
            writes.add(Write(mbbPayload, expectsReply = true))
            return replyFor(mbbPayload[0].toInt() and 0xFF, mbbPayload[1].toInt() and 0xFF)
        }

        override suspend fun sendNoReply(mbbPayload: ByteArray): Boolean {
            writes.add(Write(mbbPayload, expectsReply = false))
            return true
        }

        suspend fun emit(
            service: Int,
            command: Int,
            encrypted: Boolean = false,
            body: TlvBuilder.() -> Unit
        ) {
            incoming.emit(MbbPacket(service, command, TlvBuilder().apply(body).toByteArray(), encrypted, -1L))
        }
    }

    private companion object {
        const val SELF_PACKAGE = "com.thrall.band"
        val notification = IncomingNotification("test-key", "com.tencent.mm", "Title", "Sender", "Message")

        fun successReply(service: Int, command: Int): MbbPacket =
            MbbPacket(service, command, byteArrayOf(), false, SettingProtocol.STATUS_SUCCESS)

        fun fields(body: ByteArray): Map<Int, ByteArray> = buildMap {
            val cursor = TlvCursor(body)
            while (cursor.next()) put(cursor.tag, cursor.copyValue())
            assertTrue(cursor.valid)
        }

        fun Map<Int, ByteArray>.number(tag: Int): Long {
            val value = getValue(tag)
            return TlvCodec.readUnsignedBE(value, 0, value.size)
        }

        fun assertNotificationDelete(write: Write, id: Int) {
            val fields = write.fields(0x02, 0x06)
            assertEquals(0x7FL, fields.number(0x01))
            assertEquals(id.toLong(), fields.number(0x02))
        }
    }
}
