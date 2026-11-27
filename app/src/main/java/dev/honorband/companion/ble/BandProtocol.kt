package dev.honorband.companion.ble

import dev.honorband.companion.ble.protocol.HealthProtocol
import dev.honorband.companion.ble.protocol.SettingProtocol
import dev.honorband.companion.ble.protocol.WatchFaceProtocol
import dev.honorband.companion.ble.protocol.WorkoutProtocol
import java.util.TimeZone
import java.util.UUID

typealias LinkNegotiationResult = dev.honorband.companion.ble.protocol.LinkNegotiationResult
typealias BatteryInfo = dev.honorband.companion.ble.protocol.BatteryInfo
typealias SafeDeviceInfo = dev.honorband.companion.ble.protocol.SafeDeviceInfo
typealias BandClockInfo = dev.honorband.companion.ble.protocol.BandClockInfo
typealias DailyMotionParsed = dev.honorband.companion.ble.protocol.DailyMotionParsed
typealias MotionSamplePoint = dev.honorband.companion.ble.protocol.MotionSamplePoint
typealias MotionFrameParsed = dev.honorband.companion.ble.protocol.MotionFrameParsed
typealias SciSleepSegmentParsed = dev.honorband.companion.ble.protocol.SciSleepSegmentParsed
typealias SciSleepFrameParsed = dev.honorband.companion.ble.protocol.SciSleepFrameParsed
typealias MotionMetric = dev.honorband.companion.ble.protocol.MotionMetric
typealias WorkoutListItemParsed = dev.honorband.companion.ble.protocol.WorkoutListItemParsed
typealias WorkoutSummaryParsed = dev.honorband.companion.ble.protocol.WorkoutSummaryParsed
typealias WatchFaceItemParsed = dev.honorband.companion.ble.protocol.WatchFaceItemParsed
typealias WatchFaceHardwareParams = dev.honorband.companion.ble.protocol.WatchFaceHardwareParams

object BandProtocol {
    val VENDOR_SERVICE_UUID: UUID = UUID.fromString("c5f0ad48-cc27-48fd-9f67-8dc8e8f4a9cb")
    val VENDOR_RX_UUID: UUID = UUID.fromString("a563d757-b216-48bc-8a0f-e8dde1f916aa")
    val VENDOR_TX_UUID: UUID = UUID.fromString("2a5fc8bd-3de4-43cb-9449-354bcdeccc70")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val STATUS_SUCCESS = SettingProtocol.STATUS_SUCCESS
    const val STATUS_INVALID_FORMAT_BASE = SettingProtocol.STATUS_INVALID_FORMAT_BASE
    const val STATUS_UNSUPPORTED = SettingProtocol.STATUS_UNSUPPORTED

    const val SVC_SETTING = SettingProtocol.SVC_SETTING
    const val SVC_FITNESS = HealthProtocol.SVC_FITNESS
    const val SVC_WORKOUT = WorkoutProtocol.SVC_WORKOUT
    const val SVC_WATCHFACE = WatchFaceProtocol.SVC_WATCHFACE

    const val CMD_LINK_NEGOTIATE = SettingProtocol.CMD_LINK_NEGOTIATE
    const val CMD_SET_TIME = SettingProtocol.CMD_SET_TIME
    const val CMD_GET_TIME = SettingProtocol.CMD_GET_TIME
    const val CMD_DEVICE_INFO = SettingProtocol.CMD_DEVICE_INFO
    const val CMD_BATTERY_INFO = SettingProtocol.CMD_BATTERY_INFO
    const val CMD_SCREEN_AUTO_LIGHT_GET = SettingProtocol.CMD_SCREEN_AUTO_LIGHT_GET
    const val CMD_FIND_BAND = SettingProtocol.CMD_FIND_BAND

    const val CMD_DAILY_SUMMARY = HealthProtocol.CMD_DAILY_SUMMARY
    const val CMD_MOTION_COUNT = HealthProtocol.CMD_MOTION_COUNT
    const val CMD_MOTION_FRAME = HealthProtocol.CMD_MOTION_FRAME
    const val CMD_SCI_SLEEP_COUNT = HealthProtocol.CMD_SCI_SLEEP_COUNT
    const val CMD_SCI_SLEEP_FRAME = HealthProtocol.CMD_SCI_SLEEP_FRAME

    const val CMD_WORKOUT_LIST = WorkoutProtocol.CMD_WORKOUT_LIST
    const val CMD_WORKOUT_SUMMARY = WorkoutProtocol.CMD_WORKOUT_SUMMARY

    const val CMD_WATCHFACE_PARAMS = WatchFaceProtocol.CMD_WATCHFACE_PARAMS
    const val CMD_WATCHFACE_LIST = WatchFaceProtocol.CMD_WATCHFACE_LIST

    fun buildLinkNegotiate() = SettingProtocol.buildLinkNegotiate()
    fun parseLinkNegotiate(body: ByteArray) = SettingProtocol.parseLinkNegotiate(body)
    fun buildBatteryRequest() = SettingProtocol.buildBatteryRequest()
    fun parseBatteryReply(body: ByteArray) = SettingProtocol.parseBatteryReply(body)
    fun buildSafeDeviceInfoRequest() = SettingProtocol.buildSafeDeviceInfoRequest()
    fun parseSafeDeviceInfo(body: ByteArray) = SettingProtocol.parseSafeDeviceInfo(body)
    fun buildGetTimeClockRequest() = SettingProtocol.buildGetTimeClockRequest()
    fun parseGetTimeClock(body: ByteArray) = SettingProtocol.parseGetTimeClock(body)

    fun encodeTimezoneBytes(
        epochMillis: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault()
    ) = SettingProtocol.encodeTimezoneBytes(epochMillis, tz)

    fun buildSetTimeClockRequest(
        epochSec: Long = System.currentTimeMillis() / 1000L,
        tzBytes: Pair<Int, Int> = encodeTimezoneBytes()
    ) = SettingProtocol.buildSetTimeClockRequest(epochSec, tzBytes)

    fun buildGetScreenAutoLightRequest() = SettingProtocol.buildGetScreenAutoLightRequest()
    fun buildFindBandRequest(ring: Boolean) = SettingProtocol.buildFindBandRequest(ring)

    fun buildDailySummaryRequest() = HealthProtocol.buildDailySummaryRequest()
    fun parseDailySummary(body: ByteArray) = HealthProtocol.parseDailySummary(body)
    fun buildMotionCountRequest(startSec: Long, endSec: Long) = HealthProtocol.buildMotionCountRequest(startSec, endSec)
    fun buildMotionFrameRequest(index: Int) = HealthProtocol.buildMotionFrameRequest(index)
    fun parseMotionCount(body: ByteArray) = HealthProtocol.parseMotionCount(body)
    fun parseMotionFrame(body: ByteArray) = HealthProtocol.parseMotionFrame(body)
    fun buildSciSleepCountRequest(startSec: Long, endSec: Long) = HealthProtocol.buildSciSleepCountRequest(startSec, endSec)
    fun buildSciSleepFrameRequest(index: Int) = HealthProtocol.buildSciSleepFrameRequest(index)
    fun parseSciSleepCount(body: ByteArray) = HealthProtocol.parseSciSleepCount(body)
    fun parseSciSleepFrame(body: ByteArray) = HealthProtocol.parseSciSleepFrame(body)

    fun buildWorkoutListRequest(startSec: Long, endSec: Long) = WorkoutProtocol.buildWorkoutListRequest(startSec, endSec)
    fun parseWorkoutList(body: ByteArray) = WorkoutProtocol.parseWorkoutList(body)
    fun buildWorkoutSummaryRequest(recordId: Int, useContainer81: Boolean = false) =
        WorkoutProtocol.buildWorkoutSummaryRequest(recordId, useContainer81)
    fun parseWorkoutSummary(recordId: Int, body: ByteArray) = WorkoutProtocol.parseWorkoutSummary(recordId, body)

    fun buildWatchFaceParamsRequest() = WatchFaceProtocol.buildWatchFaceParamsRequest()
    fun parseWatchFaceParams(body: ByteArray) = WatchFaceProtocol.parseWatchFaceParams(body)
    fun buildWatchFaceListRequest() = WatchFaceProtocol.buildWatchFaceListRequest()
    fun parseWatchFaceList(body: ByteArray) = WatchFaceProtocol.parseWatchFaceList(body)
}
