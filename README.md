# 环 (`com.thrall.band`)

An **offline-first**, zero-network-permission Android companion app for **Honor Band 11 Pro** (`Milan-B39C`, tested on firmware `20.1.0.48`), built with **Kotlin + Jetpack Compose (Material 3) + Room**.

## Current build (v0.7.6)

The debug build uses `com.thrall.band` and Room v3. The device menu opens dedicated pages for health reminders, device settings, notifications, weather, music, wearable alarms, and Find Band.

The inner activity ring shows recorded exercise duration. Device settings refresh silently on success, and raise-to-wake writes are verified by reading the wearable state. Find Band sends the same start value as the official app.

Alarm changes are based on a fresh read of the wearable list. If firmware returns the ambiguous `108001` status, confirm the wearable's event-alarm list is empty before adding the first alarm. Pressure synchronization falls back to the wearable's version 3 stress file when history frames provide no valid scores.

Automatic weather responses reuse the last manually supplied current conditions. The [online weather design](docs/online-weather.md) specifies the provider, packet layouts, phone push and wearable refresh.

## Features

- **Offline storage**. The APK declares no `INTERNET` permission. Health data is stored in Room and can be exported locally as a JSON backup or daily-summary CSV.
- **BLE Link V2 & MBB TLV Stack**:
  - `LinkV2Codec` + `LinkV2StreamAssembler`: single-frame & multi-slice TX/RX, 8-bit FSN wrap-around, CRC-16/XMODEM.
  - `TlvCodec`: 7-bit continuation varint TLV reader/builder & `0x7F` status parsing.
  - `BandProtocol`: `01 01` link negotiation, `01 08` battery, `01 07` safe device metadata (no MAC/IMEI/SN/UDID queried), `01 06`/`01 05` clock & timezone sync, `01 43`/`01 46` raise-to-wake & Find Band, `07 03` daily motion summary, `07 0A`/`07 0B` 11-metric minute-bucket history (`OKlJKI` bitmap), `07 2B`/`07 2C` TruSleep stages & scores, `17 07`/`17 08` workout list/summary, `27 01`/`27 02` watchface hardware params & installed list.
- **Single-Process Connection Model**:
  - System-bound `NotificationListenerService` + `BluetoothAclReceiver` wakeup + `connectGatt(autoConnect = false)` with mutex-guarded handshake and zero idle polling.
- **Google Health Material 3 UI**:
  - **Home**. Activity rings, heart rate and blood oxygen previews, full-width HRV and sleep, and compact cards for calories, steps, exercise duration, estimated active hours, stress, and workout history. The calendar and adjacent-day controls are shared between home and detail screens.
  - **WatchFace Studio**. A fixed preview with directly draggable widgets and six on/off chips. The clock has nine built-in styles, seven weight settings, and custom TTF import. Data widgets use the bundled Nunito rounded font under the SIL Open Font License. The editor also supports photo import, five color swatches and custom HEX colors, automatic inventory refresh, and offline MagicWF deployment.
  - **Device**. Connection status and sync above a continuous list of settings. Device Settings includes time, Do Not Disturb, activity goals for steps, calories and exercise duration, and local export. HRV automatic detection is on the continuous heart-rate page. Notification settings include vibration, forwarding from all or selected apps, and an option to forward only while the phone is locked. Weather uses a local entry and a persisted temperature unit.

## Building & Testing

1. Open `honor-band-app` in Android Studio (AGP `8.7.2`, Kotlin `2.0.21`, `compileSdk = 35`, `minSdk = 33`), or use the included Gradle wrapper:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```
2. *(Optional)* To use a persistent local release/debug keystore, create `signing/keystore.properties` pointing to your `.p12` keystore (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Without `signing/keystore.properties`, Gradle automatically uses the standard Android debug keystore.

The verified connection uses an existing Android Bluetooth bond. Standalone first-time pairing and full offline setup still require device verification.
