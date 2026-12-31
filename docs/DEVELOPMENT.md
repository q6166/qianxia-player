# 开发文档

## 项目简介

浅夏影院是一款安卓端的 Emby 客户端 + IPTV 直播播放器，界面风格参考深色大海报、玻璃拟态底部导航与海报墙设计。目标是连接自建 Emby 服务器观看影视库，同时内置电视直播频道，一个 App 搞定影视与直播。

## 功能清单

- **Emby 登录**：填写服务器地址、用户名、密码登录；只保存访问令牌（AccessToken）与用户 ID，下次打开免登录；密码不落盘。
- **探索页**：大海报轮播（Backdrop 图）、继续观看（含进度条）、最新添加。
- **资源页**：影视库（Views）切换、海报墙网格、分页加载更多（每页 100 条）。
- **详情页**：大剧照、简介、年份、评分、时长；剧集的季/集列表；播放与继续播放。
- **播放页**：Media3 ExoPlayer 直链播放；外挂字幕自动加载、内嵌字幕轨道选择、倍速、进度拖动、全屏横屏；播放进度上报 Emby（开始/进度/停止），支持断点续播。
- **直播页**：内置 54 个 IPTV 频道（央视 21 + 卫视 33），按分组展示台标网格；点击播放 HLS 直播流，播放器控制器上下集按钮切台。
- **搜索**：按片名搜索电影、剧集与单集。
- **底部导航**：探索 / 直播 / 资源 / 设置。

## 技术栈

| 组件 | 选型 |
| --- | --- |
| 语言 | Kotlin 2.0.20 |
| UI | Jetpack Compose（Material 3，Compose BOM 2024.09.03） |
| 播放内核 | AndroidX Media3 ExoPlayer 1.4.1（含 HLS） |
| 图片加载 | Coil 2.7.0 |
| 网络 | OkHttp 4.12.0 + 协程 |
| JSON | org.json（系统内置） |
| 构建 | Gradle 8.7 + Android Gradle Plugin 8.5.2 |
| SDK | minSdk 26，targetSdk / compileSdk 34 |
| JDK | 17 |

## 工程结构

```
android-player/
├── settings.gradle.kts        # 仓库与模块声明
├── build.gradle.kts           # 插件版本
├── gradle.properties
├── app/
│   ├── build.gradle.kts       # 应用模块配置与依赖
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/tv-full.m3u # 内置直播频道列表（54 台）
│       ├── res/values/themes.xml
│       └── java/cn/qianxia/player/
│           ├── MainActivity.kt   # 全部 Compose 界面（探索/直播/资源/搜索/设置/详情）
│           ├── PlayerActivity.kt # ExoPlayer 播放页（影视 + 直播切台）
│           └── EmbyApi.kt        # Emby API 客户端、会话存储、M3U 解析
├── tools/fetch_deps.py        # 依赖预下载脚本（见下文构建说明）
└── docs/DEVELOPMENT.md        # 本文档
```

## 构建方法

### 常规环境

需要 JDK 17 与 Android SDK（platform 34、build-tools 34.0.0），并在 `local.properties` 中指定 `sdk.dir`，或设置环境变量：

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
gradle assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`（debug 自签名，可直接安装）。

### 本机离线构建说明

本项目最初在 Muse 的 VM 中构建，该环境中 Java 进程的 TCP 网络被策略拦截（Gradle 守护进程与依赖下载均受影响），因此采用了离线方案：

1. JDK 17、Android SDK、Gradle 8.7 均安装在 `~/workspace/tools/` 下，`source ~/workspace/tools/env.sh` 配置环境变量。
2. `tools/fetch_deps.py` 用 Python 把全部 Gradle 依赖（插件、Compose、Media3 等，含传递依赖）预下载到本地 Maven 仓库 `~/workspace/tools/local-maven`，`settings.gradle.kts` 中已将该本地仓库置于仓库列表首位。
3. Gradle 以进程内模式运行（`gradle.properties` 中 `org.gradle.daemon=false`、Kotlin 编译 `in-process`），并加 `--offline` 构建：

```bash
source ~/workspace/tools/env.sh
export GRADLE_USER_HOME=~/workspace/tools/gradle-home
export GRADLE_OPTS="-Xmx1500m -Dfile.encoding=UTF-8"
cd ~/workspace/android-player
~/workspace/tools/gradle-8.7/bin/gradle assembleDebug --no-daemon --offline
```

在普通开发机上构建时，可删除 `settings.gradle.kts` 中的本地仓库一行，并去掉 `gradle.properties` 里的离线相关配置，依赖会正常从 Google Maven / Maven Central 下载。

## Emby API 对接说明

所有请求带请求头：

```
X-Emby-Authorization: MediaBrowser Client="QianxiaPlayer", Device="Android", DeviceId="<设备UUID>", Version="0.1"
X-Emby-Token: <AccessToken>   # 登录后
```

主要接口：

| 用途 | 接口 |
| --- | --- |
| 登录 | `POST /Users/AuthenticateByName`，body `{"Username": "...", "Pw": "..."}`，取返回的 `AccessToken` 与 `User.Id` |
| 影视库 | `GET /Users/{userId}/Views` |
| 继续观看 | `GET /Users/{userId}/Items/Resume?Limit=20&Recursive=true&MediaTypes=Video` |
| 最新添加 | `GET /Users/{userId}/Items/Latest`（返回数组；为空时回退到按 `DateCreated` 排序查询） |
| 库内条目 | `GET /Users/{userId}/Items?ParentId=...&Recursive=true&IncludeItemTypes=Movie,Series&StartIndex=&Limit=100` |
| 条目详情 | `GET /Users/{userId}/Items/{itemId}` |
| 季 / 集 | `GET /Shows/{seriesId}/Seasons?UserId=`、`GET /Shows/{seriesId}/Episodes?UserId=&SeasonId=` |
| 搜索 | `GET /Users/{userId}/Items?SearchTerm=...&Recursive=true&IncludeItemTypes=Movie,Series,Episode` |
| 播放信息 | `POST /Items/{itemId}/PlaybackInfo`，取 `MediaSources[0].Id` 与外挂字幕流 |
| 播放直链 | `GET /Videos/{itemId}/stream?Static=true&MediaSourceId=...&api_key=<token>` |
| 图片 | `GET /Items/{itemId}/Images/Primary|Backdrop?MaxWidth=&Quality=90&api_key=<token>` |
| 进度上报 | `POST /Sessions/Playing`、`/Sessions/Playing/Progress`、`/Sessions/Playing/Stopped`，body 含 `ItemId`、`PositionTicks`、`IsPaused`、`PlayMethod` |

说明：

- 时间单位为 Ticks（1 秒 = 10,000,000 Ticks），续播位置来自条目 `UserData.PlaybackPositionTicks`。
- 字幕：`MediaStreams` 中 `Type=Subtitle` 且 `DeliveryMethod=External` 的流，用其 `DeliveryUrl` 作为外挂字幕配置给 ExoPlayer（按扩展名识别 srt/ass/vtt）；内嵌字幕由 ExoPlayer 轨道选择处理。
- 进度上报失败不阻塞播放（尽力而为）。
- App 允许明文 HTTP（`usesCleartextTraffic=true`），以便连接局域网内的 Emby；外网访问建议走 ZeroTier/Tailscale 组网或 HTTPS 反代。

## IPTV 直播实现说明

- 频道数据打包在 `app/src/main/assets/tv-full.m3u`，启动直播页时解析 `#EXTINF` 行中的 `tvg-logo`、`group-title` 与频道名，下一行即 HLS（m3u8）播放地址。
- 按「央视 / 卫视」分组以台标网格展示，台标图经 Coil 加载。
- 点击频道后把全部频道作为 ExoPlayer 播放列表传入播放页，控制器「上一集 / 下一集」即切台，频道名显示在媒体元数据标题中。
- 直播源为公网第三方源，可能随时间失效；失效时替换 `tv-full.m3u` 中对应地址重新打包即可。后续计划支持在 App 内导入自定义 M3U。

## 已知限制

- 未做杜比视界 / 杜比全景声透传优化，播放能力取决于设备解码器；个别编码可能解码失败，此时可在 Emby 端转码。
- 未实现：网盘（115/阿里等）、SMB/WebDAV、多服务器聚合、Trakt 同步、MoviePilot/TTD 订阅、弹幕、离线下载、EPG 节目单。
- 影视库海报墙为手动「加载更多」分页，未做无限滚动与筛选排序。
- 登录令牌保存在 SharedPreferences（应用私有目录），未做加密存储。
- 直播无节目单与回看。

## 后续计划

1. App 内导入/订阅自定义 M3U 直播源，EPG 节目单。
2. 多服务器管理与聚合搜索。
3. 追剧日历、收藏与 Trakt 同步。
4. 网盘与 SMB/WebDAV 资源接入。
5. 播放器增强：手势亮度/音量、长按倍速、片头片尾跳过、弹幕。
6. 令牌加密存储（EncryptedSharedPreferences / Keystore）。
