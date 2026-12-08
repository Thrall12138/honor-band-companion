package com.thrall.band.data

import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.protocol.HealthProtocol
import com.thrall.band.ble.protocol.SettingProtocol

internal enum class BandSwitchGroup {
    HEART, OXYGEN, SLEEP, STRESS, HRV, DEVICE, RAISE, ACTIVITY, BATTERY
}

internal data class BandSwitchReport(
    val group: BandSwitchGroup,
    val apply: (DeviceMetadataUiState) -> DeviceMetadataUiState
)

internal fun decodeBandSwitchReport(packet: MbbPacket): BandSwitchReport? {
    if (packet.isEncrypted || (packet.errorCode >= 0 && packet.errorCode != SettingProtocol.STATUS_SUCCESS)) return null
    val body = packet.body
    return when ((packet.serviceId shl 8) or packet.commandId) {
        0x072F -> HealthProtocol.parseHeartRateSwitchStatus(body)?.let { state ->
            BandSwitchReport(BandSwitchGroup.HEART) {
                it.copy(
                    continuousHrEnabled = state.continuousMeasure, smartHeartRate = state.autoMeasure,
                    heartHighAlert = if (state.raiseRemind) state.raiseValue else 0,
                    heartLowAlert = if (state.downRemind) state.downValue else 0
                )
            }
        }
        0x0730 -> HealthProtocol.parseSpo2SwitchStatus(body)?.let { state ->
            BandSwitchReport(BandSwitchGroup.OXYGEN) { it.copy(periodicSpo2Enabled = state.periodicSpo2) }
        }
        0x0731 -> HealthProtocol.parseSleepSwitchStatus(body)?.let { state ->
            BandSwitchReport(BandSwitchGroup.SLEEP) { it.copy(sciSleepEnabled = state.sleepMonitoring) }
        }
        0x0732 -> HealthProtocol.parseStressSwitchStatus(body)?.let { enabled ->
            BandSwitchReport(BandSwitchGroup.STRESS) { it.copy(stressMonitoring = enabled) }
        }
        0x073F, 0x0740 -> HealthProtocol.parseHrvDetectionSwitchStatus(body)?.let { enabled ->
            BandSwitchReport(BandSwitchGroup.HRV) { it.copy(hrvAutoDetectEnabled = enabled) }
        }
        0x019A -> SettingProtocol.parseDeviceSwitchStatus(body)?.let { state ->
            val validMask = state.capMask and state.queryMask
            if (validMask and 0x0D == 0) return null
            fun enabled(bit: Int) = (state.valMask and bit != 0).takeIf { validMask and bit != 0 }
            BandSwitchReport(BandSwitchGroup.DEVICE) {
                it.copy(
                    disconnectReminder = enabled(1) ?: it.disconnectReminder,
                    dndEnabled = enabled(4) ?: it.dndEnabled,
                    scheduleEnabled = enabled(8) ?: it.scheduleEnabled
                )
            }
        }
        0x0143 -> SettingProtocol.parseScreenAutoLightState(body)?.let { enabled ->
            BandSwitchReport(BandSwitchGroup.RAISE) { it.copy(screenAutoLight = enabled) }
        }
        0x0706 -> HealthProtocol.parseActivityRemind(body)?.let { state ->
            BandSwitchReport(BandSwitchGroup.ACTIVITY) { it.copy(activityRemindEnabled = state.enabled) }
        }
        0x0108 -> SettingProtocol.parseBatteryReply(body)?.let { battery ->
            BandSwitchReport(BandSwitchGroup.BATTERY) {
                it.copy(batteryPercent = battery.percent, chargeState = battery.chargeState)
            }
        }
        else -> null
    }
}

internal fun switchGroupForWrite(request: ByteArray): BandSwitchGroup? =
    when (((request[0].toInt() and 0xff) shl 8) or (request[1].toInt() and 0xff)) {
        0x0717, 0x071C, 0x071D, 0x0722 -> BandSwitchGroup.HEART
        0x0724 -> BandSwitchGroup.OXYGEN
        0x0716 -> BandSwitchGroup.SLEEP
        0x2009 -> BandSwitchGroup.STRESS
        0x0740 -> BandSwitchGroup.HRV
        0x0109 -> BandSwitchGroup.RAISE
        0x0707 -> BandSwitchGroup.ACTIVITY
        0x01A0, 0x01A3, 0x0B03 -> BandSwitchGroup.DEVICE
        else -> null
    }
