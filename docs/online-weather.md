# 荣耀手环 11 Pro 天气推送

适用于「环」v0.8.2 与固件 `20.1.0.48`。手机访问和风天气，在已连接的 BLE 会话里下发天气数据。

## 配置

1. 在「设备 → 天气推送 → 和风天气设置」输入控制台的项目 API Host，选择 API Key 或 JWT Token 并填入凭据。JWT 过期后需要在 App 内替换。[和风天气身份认证](https://dev.qweather.com/docs/configuration/authentication/)
2. 输入城市名称或 Location ID，也可以选择手机大致位置。在后台更新时，手机定位模式会沿用上一次在前台取得的位置。固定城市模式直接查询所选城市。沿海地区可以选填潮汐站 Location ID。[城市搜索](https://dev.qweather.com/docs/api/geoapi/city-lookup/) · [潮汐](https://dev.qweather.com/docs/api/ocean/tide/)
3. 保存后在开启推送时立即检查天气。「立即更新」可主动请求新数据。普通触发优先复用 30 分钟内的缓存。取数失败时，同一地点的缓存最多可回用 6 小时。

凭据在设备上由 Android Keystore 加密。HTTPS 请求限定在配置的和风项目域名，认证字段走请求标头。天气请求携带所选地理信息，健康记录留在本地。

## 触发时机

| 入口 | 行为 |
| --- | --- |
| 连接成功及重连成功 | 完成会话校时和初始化后，在前台或后台尝试刷新。 |
| 手环主动请求 `0F 04` | 识别 `PUSH=1` 和 `DETAILED=2`，进入同一刷新流程。 |
| 从设备页进入天气推送 | 检查缓存和刷新条件。已停留在该页时，页面恢复不会重复触发。 |
| 天气推送开启或关闭 | 开启时检查位置，处于定位模式时要求粗略位置权限及系统定位开关。关闭时向手环发送错误码 2，重连后可以补发。 |
| 荣耀系统退出睡眠 | 监听受 `com.hihonor.powergenie.receiverPermission` 保护的 `hihonor.intent.action.PG_USER_MODE`，在 `isSleep=false` 时检查天气。该入口依赖设备系统广播。 |
| 修改显示单位 | 用 `0F 05` 更新单位。已有缓存可以重发，同一路径无需再次联网。 |

## 包格式

| 命令 | 数据 |
| --- | --- |
| `0F 02/06/0A/09` | 读取实况、扩展和预报能力，声明准备发送的预报能力。 |
| `0F 01` | 天气现象、风向和风级、PM2.5、最低与最高温、城市、当前温度、摄氏数据单位、AQI、发布时间和来源。 |
| `0F 08` | 从地点当前整点组装最多 24 个逐时条目，供手环选取 6 格显示。逐日组装今天起 7 天，并用同地点的缓存或和风时光机补入昨天。缺失的天文时间按协议写入四字节零值。 |
| `0F 03` | 手环请求时发送和风提供的海平面气压。 |
| `0F 0B` | 有指定潮汐站及可用数据时，尝试发送站名、高低潮时间和潮高。手环固件对该附包的接受情况需实测。 |
| `0F 0C` | 关闭、定位权限、位置和网络错误。设备明确返回不支持时尝试旧 `0F 07`。 |

天气包的温度始终使用摄氏值，负温度按有符号字节写入。空气质量使用服务返回的地区口径，优先选中国大陆 AQI `cn-mee`。来源缺失时相应 TLV 为空。和风预报按地点当地日历分天，时间使用 Unix 秒。手动填写实况仍可使用。[和风实时天气](https://dev.qweather.com/en/docs/api/weather/weather-current/) · [逐小时预报](https://dev.qweather.com/en/docs/api/weather/weather-hourly-forecast/) · [每日预报](https://dev.qweather.com/en/docs/api/weather/weather-daily-forecast/) · [空气质量](https://dev.qweather.com/docs/api/air-quality/air-current/)

### 荣耀手环 11 Pro 真机结果

固件 `20.1.0.48` 接受当前 BLE 会话中的明文实况，返回 `100000`。同一设备拒绝明文逐时和逐日预报，返回 `115001`。荣耀运动健康发送的 `0F 08` 带应用层加密，手环返回 `100000`。当前 App 的系统蓝牙配对可以推送实况，逐时和逐日页仍需要验证可用的认证会话。天气页会单独提示预报推送失败。

和风「每日天气预报」只提供预报。补齐昨天时优先用同地点的昨日缓存，缺少缓存时尝试「时光机」。若项目没有时光机权限或历史数据暂不可用，只组装有效的逐日条目。[和风每日天气预报](https://dev.qweather.com/docs/api/weather/weather-daily-forecast/) · [和风天气时光机](https://dev.qweather.com/docs/api/time-machine/time-machine-weather/)
