package com.thrall.band.ble

import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.protocol.WatchFaceProtocol
import com.thrall.band.ble.protocol.WorkoutProtocol
import java.util.TimeZone
import java.util.UUID

typealias LinkNegotiationResult = com.thrall.band.ble.protocol.LinkNegotiationResult
typealias BatteryInfo = com.thrall.band.ble.protocol.BatteryInfo
typealias SafeDeviceInfo = com.thrall.band.ble.protocol.SafeDeviceInfo
typealias BandClockInfo = com.thrall.band.ble.protocol.BandClockInfo
typealias DailyMotionParsed = com.thrall.band.ble.protocol.DailyMotionParsed
typealias MotionSamplePoint = com.thrall.band.ble.protocol.MotionSamplePoint
typealias MotionFrameParsed = com.thrall.band.ble.protocol.MotionFrameParsed
typealias SciSleepSegmentParsed = com.thrall.band.ble.protocol.SciSleepSegmentParsed
typealias SciSleepFrameParsed = com.thrall.band.ble.protocol.SciSleepFrameParsed
typealias MotionMetric = com.thrall.band.ble.protocol.MotionMetric
typealias WorkoutListItemParsed = com.thrall.band.ble.protocol.WorkoutListItemParsed
typealias WorkoutSummaryParsed = com.thrall.band.ble.protocol.WorkoutSummaryParsed
typealias WatchFaceItemParsed = com.thrall.band.ble.protocol.WatchFaceItemParsed
typealias WatchFaceHardwareParams = com.thrall.band.ble.protocol.WatchFaceHardwareParams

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
