# 开发文档

## 项目简介

浅夏影院是一款安卓端的 Emby 客户端 + IPTV 直播播放器，界面风格参考深色大海报、玻璃拟态底部导航与海报墙设计。目标是连接自建 Emby 服务器观看影视库，同时内置电视直播频道，一个 App 搞定影视与直播。

## 功能清单

- **Emby 登录**：填写服务器地址、用户名、密码登录；只保存访问令牌（AccessToken）与用户 ID，下次打开免登录；密码不落盘。
- **探索页**：大海报轮播（Backdrop 图）、继续观看（含进度条）、最新添加。
- **资源页**：影视库（Views）切换、海报墙网格、分页加载更多（每页 60 条）。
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
X-Emby-Authorization: MediaBrowser Client="QianxiaPlayer", Device="Android", DeviceId="<设备UUID>", Version="0.2"
X-Emby-Token: <AccessToken>   # 登录后
```

主要接口：

| 用途 | 接口 |
| --- | --- |
| 登录 | `POST /Users/AuthenticateByName`，body `{"Username": "...", "Pw": "..."}`，取返回的 `AccessToken` 与 `User.Id` |
| 影视库 | `GET /Users/{userId}/Views` |
| 继续观看 | `GET /Users/{userId}/Items/Resume?Limit=20&Recursive=true&MediaTypes=Video` |
| 最新添加 | `GET /Users/{userId}/Items/Latest`（返回数组；为空时回退到按 `DateCreated` 排序查询） |
| 库内条目 | `GET /Users/{userId}/Items?ParentId=...&Recursive=true&IncludeItemTypes=Movie,Series&StartIndex=&Limit=60` |
| 条目详情 | `GET /Users/{userId}/Items/{itemId}` |
| 季 / 集 | `GET /Shows/{seriesId}/Seasons?UserId=`、`GET /Shows/{seriesId}/Episodes?UserId=&SeasonId=` |
| 搜索 | `GET /Users/{userId}/Items?SearchTerm=...&Recursive=true&IncludeItemTypes=Movie,Series,Episode` |
| 播放信息 | `POST /Items/{itemId}/PlaybackInfo`，取 `MediaSources[0].Id` 与外挂字幕流 |
| 播放直链 | `GET /Videos/{itemId}/stream?Static=true&MediaSourceId=...&api_key=<token>` |
| 图片 | `GET /Items/{itemId}/Images/Primary|Backdrop?MaxWidth=&Quality=75&api_key=<token>` |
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


## v0.2 修复记录（真机反馈）

用户小米真机反馈：直播点击闪退、影片点播放闪退、登录后资源加载慢。

### 闪退修复

- v0.1 播放页在 `onCreate` 中同步创建 media3-ui `PlayerView` 并构建 ExoPlayer，全程无异常兜底；直播与影视两条路径共用该初始化，任一环节在真机上抛异常（布局/主题膨胀、解码器初始化等）即直接闪退，且无任何日志留存。
- v0.2 播放页改为 `SurfaceView` + 自绘极简控制器（播放/暂停、进度拖动、倍速、上下台、返回、点画面显隐控制栏），不再依赖 media3-ui 布局膨胀。
- `onCreate` 全程 try/catch：初始化失败显示中文错误页并可返回；播放错误按类型给出中文提示（网络/解码/格式），不再闪退。
- ExoPlayer 采用保守配置：关闭扩展解码、启用解码器回退、限制缓冲时长、明确音频属性；直播 MediaItem 显式声明 HLS MIME 类型；外挂字幕只挂第一条默认轨，避免多条默认字幕冲突。
- 新增 `CrashLog`：全局未捕获异常与播放异常写入本地，设置页可查看最近一次异常记录，方便真机排查。
- `playbackInfo` 的登录态检查移入异常兜底，协程内异常全部捕获。

### 加载优化

- 图片改用更小的缩略图：海报 MaxWidth 400→300、背景图 1000→720、剧集图 500→360，Quality 90→75，弱网/组网带宽下体积明显减小。
- 探索页「继续观看」与「最新添加」并行请求；详情页详情与季列表并行请求。
- 列表接口去掉体积大的 `Overview` 字段，限制图片类型与数量（`EnableImageTypes`/`ImageTypeLimit=1`）；海报墙分页 100→60 条。
- OkHttp 改为全 App 共享单例并配置连接池，复用连接；超时收紧（连接 10s/读 20s）。
- Coil 配置内存+磁盘（150MB）图片缓存且不严格遵循服务器缓存头，海报与台标二次打开直接命中缓存。

### 验证情况

- v0.2 APK 已离线构建成功并通过 aapt2 校验（versionCode 2 / versionName 0.2）。
- 构建环境无真机/模拟器，播放链路仍需真机确认：直播点击、影片播放、资源加载速度；若仍异常，设置页的异常记录可定位原因。

## v0.3 迭代记录（真机反馈）

用户真机反馈：影片播放正常、资源加载变快；但直播播放一会儿就提示「直播源失效」；并建议资源渐进加载（先显示标题和图片、海报墙先出来，后台加载详情与剧集）。

### 直播断流原因分析

在构建环境用 curl 抽查内置直播源（CCTV-1、湖南卫视等国内运营商 IP 的 HLS）：

- 播放列表窗口很短：仅 5 个分片、约 26 秒（`EXT-X-TARGETDURATION:6`），分片滑出窗口后旧地址直接 404（实测 20 个分片前的地址返回 404）。
- 分片体积大：单个约 5–6MB / 5.3 秒，码率约 8–9 Mbps；源站下载速度波动大（实测 87KB/s–731KB/s），低于码率时缓冲被耗尽、播放位置掉出窗口，随后分片 404。
- 响应头 `Connection: close`，每个分片都要新建连接；未发现 User-Agent 限制（浏览器/ExoPlayer/VLC 等 UA 均可取分片），也无重定向。
- v0.2 对直播错误直接判「源失效」，把可恢复的断流变成了死局。

### 直播重连策略（v0.3）

- **加载层重试**：直播模式使用自定义 `LoadErrorHandlingPolicy`，分片/播放列表加载失败至少重试 8 次（间隔 1–4 秒），重试时会重新拉取播放列表拿到最新窗口。
- **播放层自动重连**：`onPlayerError` 时直播不立即报错，按 1s/2s/4s 退避自动重连最多 5 次，期间显示「正在重连…（第 n/5 次）」；重连时重建 MediaItems 强制重新拉取 m3u8。成功出画面后重置计数。5 次耗尽才提示失效，并提供「重试」「换一台」按钮；手动换台取消待执行的重连。
- **卡顿看门狗**：直播 buffering 超过 10 秒视为断流，主动触发一次重连。
- **DataSource**：常见浏览器 User-Agent、连接超时 8s、读取超时 20s、允许跨协议重定向。
- **直播配置**：`LiveConfiguration` 目标偏移 10s（贴近直播边缘，避免掉出短窗口），允许 0.97–1.05 倍速微调追赶；直播缓冲加大（20–60s）并按时长优先。点播的缓冲与重试策略保持 v0.2 不变，两条路径互不影响。

### 渐进加载（v0.3）

- **探索页**：骨架屏先行（大海报与海报行占位）；「继续观看」「最新添加」并行请求、谁先回来谁先渲染，不再整页转圈等待两者都完成。
- **资源页**：首屏先请求 24 条立即渲染海报墙，后台再补齐到 60 条；首屏未到时显示骨架网格；分页「加载更多」保持不变。海报卡标题先行，图片未到时显示片名首字占位，图片懒加载并走 Coil 缓存。
- **详情页**：打开即展示已有海报/标题/年份/评分，简介与季/集列表后台加载后填充，加载中显示骨架占位而非整页等待。
- 列表接口仍只取最小字段（标题、年份、评分、图片），详情字段只在详情页请求。

### 验证情况

- v0.3 APK 离线构建成功并通过 aapt2 校验（versionCode 3 / versionName 0.3）。
- 直播源结论来自构建环境 curl 抽查，未做真机验证；需真机确认：直播长时间播放是否还会断、断后能否自动重连恢复、海报墙首屏速度。

## v0.4 迭代记录（直播备用源自动切换）

背景：内置 54 个频道中 36 个在同一台主源服务器 `183.129.255.66:8480`（`http://183.129.255.66:8480/hls/{id}/index.m3u8`），是单点故障，晚会等高峰时段有拥堵/断流风险。备用服务器为 `36.110.54.118:866`（`http://36.110.54.118:866/hls/{备用id}/index.m3u8`），但其 id 编排与主源不同（例如 CCTV-5+ 主源 id 6、备用 id 13；湖南卫视主源 id 32、备用 id 24），且东方卫视、浙江卫视、CGTN 的主源不是主源服务器的 `/hls/{id}/` 格式，所以不能按主源 id 推导备用地址，必须按频道名查表。

2026-12-31 逐个抽帧核验备用服务器各 id 的真实频道台标后，确认 23 个频道有备用源（频道名 → 备用 id）：

- CCTV-1 综合→1、CCTV-2 财经→2、CCTV-3 综艺→3、CCTV-4 中文国际→4、CCTV-5 体育→5、CCTV-5+ 体育赛事→13、CCTV-6 电影→6、CCTV-7 国防军事→7、CCTV-8 电视剧→8、CCTV-9 纪录→9、CCTV-10 科教→10、CCTV-12 社会与法→11、CCTV-14 少儿→12
- CGTN 英语→17、东方卫视→28、湖南卫视→24、浙江卫视→29、江苏卫视→27、北京卫视→14、广东卫视→32、深圳卫视→26、山东卫视→33、湖北卫视→30

覆盖范围包含跨年晚会常用的 CCTV-1、CCTV-3、湖南卫视、江苏卫视、东方卫视、浙江卫视。其余 31 台（CCTV-11/13/15/16/17、CCTV+ 1/2、重庆/河南/安徽等卫视）无已核验备用源，不做猜测映射，行为与 v0.3 完全一致。

### 切换策略

- 实现在 `PlayerActivity.backupUrlFor(channelName)`：按频道名（以 `assets/tv-full.m3u` 名称为准，trim 后精确匹配，另有按完整频道名包含的容错匹配、长名优先，不会把 CCTV-10/11 误配到 CCTV-1）查 `BACKUP_ID_BY_CHANNEL_NAME` 表生成备用 URL；不在表中的频道返回 null。
- 播放失败/卡顿看门狗触发重连时，先按 v0.3 逻辑在当前源重连 2 次；第 3 次起在主/备源之间轮换（切备用 → 切回主 → 再切备用），切到备用源时界面提示「已切换备用源」（状态文案 + Toast）。
- 总重连次数上限保持 v0.3 的 5 次，耗尽后提示失效并提供「重试」「换一台」；手动「重试」与手动换台都重置回主源优先。
- 播放列表中只有当前频道在切备用时换地址（`buildLiveItems` 按当前频道名查表），其余频道始终主源；换台时若正用备用源会重建播放列表确保回到主源。
- 成功出画面后重置重连计数但保留当前源，下次断流仍先在当前源重连 2 次再轮换。
- 点播/渐进加载逻辑未改动。

### 验证情况

- v0.4 APK 离线构建成功并通过 aapt2 校验（versionCode 4 / versionName 0.4）。
- 备用源映射来自逐个抽帧的台标核验；切换逻辑未做真机验证，需真机确认：主源断流后能否自动切到备用源并出画面、切换提示是否正常、无备用源频道行为是否与 v0.3 一致。
