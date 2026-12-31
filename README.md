# 浅夏影院（Qianxia Player）

安卓端的 Emby 客户端 + IPTV 直播播放器，深色大海报 UI，连接自建 Emby 服务器看影视库，内置 54 个电视直播频道。

## 功能

- **Emby 登录**：填写服务器地址、用户名、密码，保存令牌免登录（密码不落盘）
- **探索**：大海报轮播、继续观看、最新添加
- **资源**：影视库切换、海报墙、分页加载
- **详情**：剧照、简介、评分、季/集列表
- **播放**：ExoPlayer 直链播放、外挂/内嵌字幕、倍速、进度拖动、断点续播、进度上报 Emby
- **直播**：央视 21 + 卫视 33 共 54 台，台标网格，播放中切台，断流自动重连
- **搜索**：电影 / 剧集 / 单集

## 技术栈

Kotlin + Jetpack Compose（Material 3）+ Media3 ExoPlayer + Coil + OkHttp。
minSdk 26，targetSdk 34，JDK 17，Gradle 8.7，AGP 8.5.2。

## 构建

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
gradle assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。

> 注：本项目最初在 Java 网络受限的 VM 中离线构建，`settings.gradle.kts` 中有一行本地 Maven 仓库配置，`tools/fetch_deps.py` 为依赖预下载脚本。在普通开发机上构建可删除本地仓库一行，依赖将从 Google Maven / Maven Central 正常下载。详见 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)。

## 使用

1. 安装 APK（小米手机需允许「安装未知来源应用」）。
2. 打开 App → 设置页，填写 Emby 服务器地址（示例 `http://192.168.1.10:8096`，外网可用 ZeroTier/Tailscale 地址或域名）、用户名、密码，点登录。
3. 探索页看影视库，直播页直接看电视（不用登录）。

## 文档

开发细节、Emby API 对接、IPTV 实现与后续计划见 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)。

## 已知限制

- 直播源为公网第三方源，可能失效
- 未实现网盘、SMB/WebDAV、多服务器聚合、Trakt、订阅联动、弹幕、EPG
- 杜比视界/全景声取决于设备解码能力


## 版本记录

- **v0.3**：直播断流自动重连（加载层重试+播放层退避重连+卡顿看门狗），不再一断就报「源失效」；资源渐进加载（骨架屏先行、海报墙首屏优先、详情后台填充）。
- **v0.2**：修复真机点击直播/影片播放闪退（播放页改自绘控制器、全异常兜底、崩溃记录）；资源加载优化（图片缩略图、并行请求、连接池与图片缓存、列表字段精简）。
- **v0.1**：首版，Emby 登录/影视库/播放 + 54 个 IPTV 直播频道。

## 声明

该项目为 AI 自动生成，不具备任何内置资源，如有问题可留言。
