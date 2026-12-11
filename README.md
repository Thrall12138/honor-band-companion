# 环 (`com.thrall.band`)

An **offline-first** Android companion app for **Honor Band 11 Pro** (`Milan-B39C`, tested on firmware `20.1.0.48`), built with **Kotlin + Jetpack Compose (Material 3) + Room**. Weather can use an optional QWeather connection configured on the phone.

## Current build (v1.0.4)

`com.thrall.band` uses Room v4, local release signing (`signing/keystore.properties`), and R8 code & resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`). First-run launches open a unified permission & background setup guide (`BLUETOOTH_CONNECT`, notification listener access, battery optimization exemption, incoming call state/call-log/contacts/answer-call permissions, calendar read permission, and precise + background location for phone-based weather), which can also be reopened later from App Settings or Device status. The device menu opens dedicated pages for health reminders, device settings, notifications & incoming calls, weather, music, wearable alarms, and Find Band.

Connection and reconnection trigger clock calibration plus an offline health and workout refresh. The band follows the phone's time zone and 12/24-hour format. Home pull-to-refresh and the device Sync button use the same health queue. Supported band reports schedule the relevant health datasets, workouts or recovery heart rate.

The app remembers the selected Android Bluetooth bond. Select the target in Device when several Honor Band 11 Pro units are paired. Local health history is shared across paired bands in a single database, while incremental sync cursors are tracked separately per band. The app keeps records already saved when a page fails and retries the incomplete time window. Workout recovery values appear in workout details when supplied by the band.

The inner activity ring shows recorded exercise duration. Device settings refresh silently on success, and raise-to-wake writes are verified by reading the wearable state. Find Band sends the same start value as the official app.

Alarm changes are based on a fresh read of the wearable list. If firmware returns the ambiguous `108001` status, confirm the wearable's event-alarm list is empty before adding the first alarm. Pressure synchronization falls back to the wearable's version 3 stress file when history frames provide no valid scores.

Band reports update health monitoring and disconnect reminder settings as they arrive. Health and device settings pages also refresh when the band reconnects.

In Device → Weather Push → QWeather Settings, enter the project API Host, an API key or JWT, and a city or select phone location. Current conditions and the forecast are pushed using the band’s weather protocol. [Weather configuration and protocol](docs/online-weather.md)

## Features

- **Offline storage**. Settings → Backup & restore opens JSON export, daily-summary CSV export, and recovery. JSON includes daily history, minute samples, sleep, HRV, intensity, and workout records. It reads previous app exports and imports records that are missing locally.
- **BLE Link V2 & MBB TLV Stack**:
  - `LinkV2Codec` + `LinkV2StreamAssembler`: single-frame & multi-slice TX/RX, 8-bit FSN wrap-around, CRC-16/XMODEM.
  - `TlvCodec`: 7-bit continuation varint TLV reader/builder & `0x7F` status parsing.
  - `BandProtocol`: `01 01` link negotiation, `01 08` battery, `01 07` safe device metadata (no MAC/IMEI/SN/UDID queried), `01 06`/`01 05` clock & timezone sync, `01 43`/`01 46` raise-to-wake & Find Band, `07 03` daily motion summary, `07 0A`/`07 0B` 11-metric minute-bucket history (`OKlJKI` bitmap), `07 2B`/`07 2C` TruSleep stages & scores, `17 07`/`17 08` workout list/summary, `27 01`/`27 02` watchface hardware params & installed list.
- **Single-Process Connection Model**:
  - System-bound `NotificationListenerService`, target-only Bluetooth ACL events and application foreground events feed one connection manager with bounded reconnect attempts.
  - [Connection and recovery](docs/connection-and-recovery.md) documents the handshake, foreground step gate, and recovery scenarios.
- **Google Health Material 3 UI**:
  - **Home**. Activity rings, heart rate and blood oxygen previews, full-width HRV and sleep, and compact cards for calories, steps, exercise duration, estimated active hours, stress, and workout history. Cards use a distinct theme surface. The calendar and adjacent-day controls are shared between home and detail screens; swiping right steps through earlier days until the earliest recorded day before opening the navigation drawer, while swiping left advances toward today and then switches to Device (and swiping right on Device returns to Home).
  - **WatchFace Studio**. The sidebar opens a fixed preview with directly draggable widgets, exact X/Y coordinate inputs for clock and every widget, and 10 data widgets (including date, month, and Chinese/English weekdays). Weather uses the band's signed current temperature. The clock has built-in styles, weight settings, and custom TTF import, and each data widget supports an independent size in watch-face pixels, built-in fonts, custom TTF font import, and custom colors (defaulting to the clock color). The editor also supports photo import, five color swatches and custom HEX colors, automatic inventory refresh, and offline MagicWF deployment.
  - **Device**. Connection status, prompt battery sync, and health sync above a continuous list of settings. Device Settings includes time, Do Not Disturb, 7-day phone calendar sync, and activity goals for steps, calories and exercise duration. HRV automatic detection is on the continuous heart-rate page. Notifications include native incoming call alerts with band hangup/mute alongside app notification forwarding. Find Phone supports the firmware's fixed ring and stop frames and uses an alarm sound and vibration.
  - **Settings**. The sidebar opens text-free palette previews for wallpaper and preset colors, Monet style and color standard, predictive back, and health data backup and restore. The default is Tonal Spot with Spec 2025.

## Building & Testing

1. Open `honor-band-app` in Android Studio (AGP `8.7.2`, Kotlin `2.0.21`, `compileSdk = 35`, `minSdk = 33`), or use the included Gradle wrapper:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```
2. For a signed release build, configure `signing/keystore.properties` with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword` for your keystore. Use the same signing key as the installed app when updating it.
3. To test scrolling performance on a connected phone, run `./gradlew :app:installRelease`. This installs the release APK with the baseline profile for the device's Android version.

The verified connection uses an existing Android Bluetooth bond. Standalone first-time pairing and full offline setup still require device verification.
