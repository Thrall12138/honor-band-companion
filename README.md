# Honor Band Companion (`dev.honorband.companion`)

An **offline-first**, zero-network-permission Android companion app for **Honor Band 11 Pro** (`Milan-B39C`, tested on firmware `20.1.0.48`), built with **Kotlin + Jetpack Compose (Material 3) + Room**.

## Features (v0.1.0)

- **Zero Network Permissions**: Declares only `android.permission.BLUETOOTH_CONNECT`; no `INTERNET` permission. All health metrics remain strictly in local Room SQLite storage.
- **BLE Link V2 & MBB TLV Stack**:
  - `LinkV2Codec` + `LinkV2StreamAssembler`: single-frame & multi-slice TX/RX, 8-bit FSN wrap-around, CRC-16/XMODEM.
  - `TlvCodec`: 7-bit continuation varint TLV reader/builder & `0x7F` status parsing.
  - `BandProtocol`: `01 01` link negotiation, `01 08` battery, `01 07` safe device metadata (no MAC/IMEI/SN/UDID queried), `01 06`/`01 05` clock & timezone sync, `01 43`/`01 46` raise-to-wake & Find Band, `07 03` daily motion summary, `07 0A`/`07 0B` 11-metric minute-bucket history (`OKlJKI` bitmap), `07 2B`/`07 2C` TruSleep stages & scores, `17 07`/`17 08` workout list/summary, `27 01`/`27 02` watchface hardware params & installed list.
- **Single-Process Connection Model**:
  - System-bound `NotificationListenerService` + `BluetoothAclReceiver` wakeup + `connectGatt(autoConnect = false)` with mutex-guarded handshake and zero idle polling.
  - One-tap **Pause BLE Takeover (Yield to Stock App)** toggle to cleanly release GATT when switching back to the official Honor Health app.
- **Google Health Material 3 UI**:
  - **Today**: Concentric activity rings (Steps, Calories, Active Minutes), HR sparkline, SpO2 & elevation, TruSleep stage summary, latest workout card.
  - **Trends**: 24-hour hourly step bar chart, continuous heart-rate curve, and TruSleep hypnogram timeline.
  - **WatchFace Studio**: Live `27 01` hardware card (`286 × 482`, `productShape=2`) + interactive free-drag pixel `(X, Y)` custom photo watchface canvas previewer.
  - **Device**: Model/firmware info, Find Band, Time Sync, Notification Listener shortcut, BLE yield switch, and activity goal sliders.

## Building & Testing

1. Open `honor-band-app` in Android Studio (AGP `8.7.2`, Kotlin `2.0.21`, `compileSdk = 35`, `minSdk = 33`), or use the included Gradle wrapper:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```
2. *(Optional)* To use a persistent local release/debug keystore, create `signing/keystore.properties` pointing to your `.p12` keystore (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Without `signing/keystore.properties`, Gradle automatically uses the standard Android debug keystore.

> Note: v0.1.0 connects over an existing OS Bluetooth bond created with the band. Standalone first-time pairing (`01 13` / `01 0F` / `01 0E`) is planned for a future milestone.
