# 荣耀手环 11 Pro 天气推送

手机访问和风天气，在已连接的 BLE 会话里下发天气数据。下方真机记录使用「环」v0.8.6 与固件 `20.1.0.48`。

## 配置

1. 在「设备 → 天气推送 → 和风天气设置」输入和风控制台的 API Host 和 API Key。申请步骤和接口清单见天气推送页底部的「和风天气配置教程」。[和风天气身份认证](https://dev.qweather.com/docs/configuration/authentication/)
2. 在项目凭据的「API 限制」中选择「指定 API」，勾选 **GeoAPI、空气质量、时光机、天气预报**。使用潮汐推送时，另外勾选「海洋」。[和风 API 限制说明](https://dev.qweather.com/docs/best-practices/security-guidelines/#设置api限制)
3. 输入城市名称或 Location ID，也可以选择手机大致位置。已有位置时，手环刷新和气压请求只查看系统近 15 分钟内的最近位置，位移达到 0.05° 时查询新城市。定位关闭、缺少权限或暂时取不到位置时沿用上次位置。首次使用且无可用位置时向手环报告相应错误。前台主动定位最多等待 5 秒，失败后普通触发冷却 120 秒。固定城市模式直接查询所选城市。沿海地区可以选填潮汐站 Location ID。[城市搜索](https://dev.qweather.com/docs/api/geoapi/city-lookup/) · [潮汐](https://dev.qweather.com/docs/api/ocean/tide/)
4. 保存配置并开启推送后会立即检查天气。手机端「立即更新」始终请求新数据。普通触发优先复用 30 分钟内的缓存，未来逐时缺项或今天起 7 天缺项时会检查更新。联网失败时，同地点的实况缓存最多回用 6 小时。和风只返回新实况时，缺失的逐时或逐日分节可沿用同地点 6 小时内的有效缓存，分节保留原始取数时间。

凭据在设备上由 Android Keystore 加密。HTTPS 请求限定在配置的和风项目域名，认证字段走请求标头。天气请求携带所选地理信息，健康记录留在本地。

## 触发时机

| 入口 | 行为 |
| --- | --- |
| 连接成功及重连成功 | 完成会话校时和初始化后，在前台或后台尝试刷新。 |
| 手环主动请求 `0F 04` | 识别 `PUSH=1` 和 `DETAILED=2`。完整缓存满 60 秒即联网更新，60 秒内连续请求复用本轮取数。同一会话在取数阶段的请求合并，进入发送阶段后到达的新请求会再次实际下发天气或错误码。手机端 5 秒发送防抖不拦截手环请求。 |
| 从设备页进入天气推送 | 检查缓存和刷新条件。已停留在该页时，页面恢复不会重复触发。 |
| 天气推送开启或关闭 | 开启时检查位置，手机位置模式首次定位需要粗略位置权限和系统定位。关闭时向手环发送错误码 2，重连后可以补发。 |
| 荣耀系统退出睡眠 | 监听受 `com.hihonor.powergenie.receiverPermission` 保护的 `hihonor.intent.action.PG_USER_MODE`，在 `isSleep=false` 时检查天气。该入口依赖设备系统广播。 |
| 修改显示单位 | 用 `0F 05` 更新单位。已有缓存可以重发，同一路径无需再次联网。 |

## 包格式

| 命令 | 数据 |
| --- | --- |
| `0F 02/06/0A` | 分别读取实况、扩展和预报能力，每项等待 3.5 秒。同一会话复用已确认的能力，超时或无效的项目在下次推送时重查。 |
| `0F 09` | 完整预报的声明默认置位 `01`。收到设备的天文能力字段且潮汐列表非空时另置位 `02`，位图为 `03`。 |
| `0F 01` | 天气现象、风向和风级、PM2.5、最低与最高温、城市、当前温度、摄氏数据单位、AQI、发布时间和来源。 |
| `0F 08` | 只发送连续 24 小时和昨天至未来第 6 天共 8 日的完整预报，含命令头共 696 字节。优先取地点当前整点后的第 1 至第 24 个整点。跨整点缓存只剩后续 23 个连续整点时，用当前整点的缓存条目或实况补齐第一项。日出、日落等字段按设备能力填充，缺失时间写为四字节零值。 |
| `0F 03` | 手环请求时发送和风提供的海平面气压。 |
| `0F 0B` | 有指定潮汐站及可用数据时，尝试发送站名、高低潮时间和潮高。手环固件对该附包的接受情况需实测。 |
| `0F 0C` | 关闭、定位权限、位置和网络错误。设备明确返回不支持时尝试旧 `0F 07`。 |

天气包的温度始终使用摄氏值，负温度按有符号字节写入。空气质量使用服务返回的地区口径，优先选中国大陆 AQI `cn-mee`。来源缺失时相应 TLV 为空。和风预报按地点当地日历分天，时间使用 Unix 秒。[和风实时天气](https://dev.qweather.com/en/docs/api/weather/weather-current/) · [逐小时预报](https://dev.qweather.com/en/docs/api/weather/weather-hourly-forecast/) · [每日预报](https://dev.qweather.com/en/docs/api/weather/weather-daily-forecast/) · [空气质量](https://dev.qweather.com/docs/api/air-quality/air-current/)

昨日天气优先使用同地点的缓存。手机定位更新时，相同 Location ID 或同一时区内经纬度各相差小于 0.25° 的位置可继续使用昨日记录。切换固定城市、定位模式或项目 Host 时会清理位置与缓存。缺少昨日记录时查询和风时光机，已有 Location ID 会直接使用，最多等待 10 秒。失败后普通触发 15 分钟可重试，手环详情请求 60 秒可重试，手机端「立即更新」可立即重试。

预报不足 24 小时或 8 天时仍单独下发实况，设置页会显示实际条目数。完整预报收到 `115001` 时，设置页提示当前连接无法推送预报。实况、预报能力声明或预报收到 `100004` 时，提示打开一次荣耀运动健康恢复鉴权。设置页也显示城市、实况温度及定位或取数的回退结果。

### 荣耀手环 11 Pro 真机结果

2026-11-30 21:13（香港时间），ADB `127.0.0.1:5037` 可访问。保留 Milan-B39C（固件 `20.1.0.48`）现有配对，正常刷新荣耀运动健康 `17.26.10.301`。同一时段，「环」v0.8.6 也响应了手环的详细天气请求 `0F 04`。Android 蓝牙转储显示两个 App 的 GATT 客户端共用一条 LE ACL。以下为 `adb logcat -v threadtime` 的天气元数据摘录。

| 香港时间 | 日志标签 | 观测 |
| --- | --- | --- |
| `21:13:28.557` | `BandCompanion` | `WEATHER_REQUEST type=2`，开始处理手环的详细天气请求。 |
| `21:13:29.290` / `29.715` / `30.205` | `BandCompanion` | 依次写出 `0F 09`、`0F 01`、`0F 08`。 |
| `21:13:30.730` / `31.198` | `BandCompanion` | `WEATHER_FORECAST hours=24 days=7 bytes=652 flagsStatus=100000 status=115001`，随后记录 `current=true forecast=false`。 |
| `21:13:30.180` → `30.718` / `30.729` → `31.197` | `BT@MbbLogger` | 官方 `0F 09` 声明和 `0F 01` 实况分别收到 `100000`。声明内容为 3 字节。 |
| `21:13:31.213` → `31.742` | `BT@MbbLogger` | `from app: 15 8 694` → `from device: 100000 15 8 6`。 |
| `21:13:32.828` → `32.938` / `36.968` → `36.997` | `BT@MbbLogger` | 两次再次记录官方 `0F 08`，均为 694 字节业务内容，均返回 `100000`。 |

`classes28.dex` 的 `btdomain.utils.IPLkp`（`0x2f6430`、`0x2f6494`）说明 `BT@MbbLogger` 的发送行是服务号、命令号、`Message.getContent()` 长度，接收行在这三列前加解析后的状态。这些日志位于业务会话层。当前窗口没有保存可复核的 HCI 预报帧，现有 logcat 也没有出现插件的 `PacketProcessor` 封包日志。

### 2026-12-01 明文预报复测

「环」v0.8.6 在同一手环上两次响应 `0F 04`，逐时、逐日预报均获手环确认。已安装 APK 与工作区 `app-debug.apk` 的 SHA-256 一致。发送路径仍是 `BandConnectionManager` 的明文 Link V2。两次 `0F 08` 窗口内均未见官方 App 的天气发送日志。

| 香港时间 | `BandCompanion` 记录 | 结果 |
| --- | --- | --- |
| `09:59:05.819` → `09:59:06.334` | `BAND_TX svc=15 cmd=8` → `WEATHER_FORECAST hours=24 days=8 bytes=696 flagsStatus=100000 status=100000` | `09:59:06.880` 记录 `result=FULL`。 |
| `10:00:03.775` → `10:00:04.298` | `BAND_TX svc=15 cmd=8` → `WEATHER_FORECAST hours=24 days=8 bytes=696 flagsStatus=100000 status=100000` | `10:00:04.777` 记录 `result=FULL`。 |

固件 `20.1.0.48` 已实测可接受明文 `0F 08`。`115001` 的主要排查方向转为逐日列表是否完整。昨晚 7 天失败，今天 8 天成功。官方成功请求的业务内容为 694 字节，和今天「环」的 696 字节扣除命令头后的长度一致。

### 官方发送路径与加密

以下偏移都是相应 DEX 的 `code_item` 文件偏移。测试机安装的官方 APK 与工作区使用的样本一致，SHA-256 为 `63ba6c272ec2bea9be512a7f0d464b2d8cbb80de490b9f3f240ea440dda067a3`。

| 证据位置 | 行为 |
| --- | --- |
| `classes7.dex` `SendWeatherToDeviceLogic.sendCapability`（`0x360eb8`）、`sendFutureWeatherAssemble`（`0x360fc0`） | 声明按条件把 `01`（预报）和 `02`（日月潮汐）加入能力列表。预报用 `WeatherRepository.getFutureWeatherConfig`（`0x365274`）填充逐时、逐日条目。 |
| `classes28.dex` `WeatherComponentImpl.setFutureWeather`（`0x2e2f68`）、请求构建器（`0x2f2208`）、会话发送（`0x2f23e8`） | `0F 08` 保留构建器默认的 `true`，并传给 `Message.setIsEncrypt()`。 |
| `classes28.dex` `NearbyManagerWrapper`（`0x2b9250`、`0x2b93bc`）、`ConfigurationQueryUtil`（`0x2c2fe0`、`0x2c2da8`）、`DirectNearbyManager.sendMessage`（`0x2b8ec4`） | 测试机查询不到 `com.hihonor.nearby` 的 `MBB_PROXY` 服务，也查询不到 `REMOTE_CHANNEL` 服务。结合官方 App 持有该 LE GATT 链路，证据指向 Nearby 直连。直连分支通过 `MbbConnection.sendMessage` 传 `0x21`（请求加密）或 `0x11`（明文）。 |
| `classes28.dex` `DirectNearbyManager`（`0x2b88a0`）、`classes5.dex` `MbbLinkWrapper`（`0x550624`、`0x550690`、`0x5507f0`）及 `PluginManager`（`0x55124c`、`0x550f98`、`0x55136c`） | 实现由 `DexClassLoader` 从 APK 的 `assets/ml10000030` 加载。离线按加载器解包并核过归档校验。插件版本 `10000030`，内含 `classes.dex`，SHA-256 为 `ac5c4b2d3b92b2a82bcb5bb23f99faad71d5fd9746f20b5292c6745b3061633f`。 |
| 插件 `classes.dex` `MbbBleConnection.sendMessage`（`0x9454`）、`send`（`0x9438`）、`CryptoProcessor.processTransportData`（`0xcc58`） | BLE 实现先检查会话是否启用加密，再检查发送参数的 `0x20` 位。两者都满足才进入 `encryptData`。BR 实现（`0xa104`、`0xa0e8`）直接把业务包交给 `PacketProcessor`。 |
| 插件 `CryptoProcessor.encryptData`（`0xcb04`）、`MbbBleConnection$1.onLinkParamUpdated`（`0x8784`）、`onEncryptParamUpdated`（`0x86ec`） | 协商版本 `4` 走 AES-GCM，`1` 走 AES-CBC。业务包保留 `0F 08` 两字节，启用标记、IV 和密文使用 `7C`、`7D`、`7E`。`LinkProtoUtils.isEncrypted`（`0xfd84`）检查 `7C 01 01`。 |
| 插件 `PacketProcessor.processTransportData`（`0xcee4`）、`LinkProtoUtils.packData`（`0x102e4`）、`getControl`（`0x10278`）、`TransportProcessor.processTransportData`（`0xd118`）、`MbbBleTransmission.sendMessage`（`0xe208`） | 先按最大帧长封 Link V2，再按传输 MTU 分块写 GATT。单帧开销为 6 字节。`0x21` 与 `0x11` 的 `0x02` 位均为 0，因此两者单帧控制字节同为 `00`。判断实际加密需看业务包的 `7C 01 01` 等标记。 |

同一型号和固件此前的独立协商读到 `authVer=4`，支持 AES-GCM 是本机官方直连会话的当前解释。此次 `0F 08` 的实际加密标记、协商版本和发送帧仍待真机采样确认。既有记录中的官方加密成功也缺少原始预报帧。[既有真机协商记录](../../CODEX-NOTES.md#L119) · [预报 TLV 规格](../../docs/RE-WP2-DAILY-TOOLS.md#小时及多日预报-0f-08)

### 伴侣 App 协议对照

- `WeatherBandDelivery.deliver()` 在完整预报下发前发 `0F 09 01 01 <bitmap>`。当前实现仅在设备返回天文能力字段且潮汐列表非空时发送位图 `03`，其余完整预报使用 `01`。上文历史采样的 `flagsStatus=100000` 确认当时手环接受了声明。[WeatherBandDelivery.kt](../app/src/main/java/com/thrall/band/weather/WeatherBandDelivery.kt)
- `DailyToolsProtocol.futureWeather()` 与官方静态字段表一致，使用 `81/82` 和 `90/91`，带日期、温度、天气现象和天文 TLV。两边先统一为业务内容长度再比较。「环」的 652 字节含两字节命令头，内容长 650 字节。官方日志的内容长 694 字节，相差 44 字节，恰好是一个满字段 `91` 条目的长度。按相同字段宽度，官方长度与 24 小时、8 天相符。「环」本次只有 7 天，官方逐项数量、天文缺省编码和时间戳仍需比对。[DailyToolsProtocol.kt](../app/src/main/java/com/thrall/band/ble/protocol/DailyToolsProtocol.kt#L159) · [24 小时、8 天的 696 字节编码测试](../app/src/test/java/com/thrall/band/OnlineWeatherAndSwitchReportsTest.kt#L32)
- `BandConnectionManager.writePayload()` 直接给明文 MBB 加 Link V2 帧。按该固件既有协商值 `maxFrame=1018`、链路 MTU `495`，在 ATT MTU 为 `512` 时，652 字节和 696 字节都装入单帧，分别为 658 字节和 702 字节，再拆成 `495 + 163` 或 `495 + 207` 两次 GATT 写入。现有日志只记录完整业务请求，实际帧长与 ATT 块边界未采样。[BandConnectionManager.kt](../app/src/main/java/com/thrall/band/ble/BandConnectionManager.kt#L390) · [LinkV2Codec.kt](../app/src/main/java/com/thrall/band/ble/LinkV2Codec.kt#L57)
- `115001` 是历史采样中 7 日预报的 `0F 08` 回包状态。当前实现确认日期和小时窗口齐全后才发送预报，并按拒收状态更新设置页。[逐日过滤](../app/src/main/java/com/thrall/band/weather/QWeatherClient.kt) · [状态解析](../app/src/main/java/com/thrall/band/ble/TlvCodec.kt#L168)

和风「每日天气预报」只提供预报。项目缺少时光机权限或历史数据暂不可用时，手环仍可收到实况。[和风每日天气预报](https://dev.qweather.com/docs/api/weather/weather-daily-forecast/) · [和风天气时光机](https://dev.qweather.com/docs/api/time-machine/time-machine-weather/)
