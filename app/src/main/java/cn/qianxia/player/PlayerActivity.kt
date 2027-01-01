package cn.qianxia.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 播放页 v0.2：不再使用 media3-ui 的 PlayerView（其布局/主题膨胀是 v0.1
 * 真机点击播放即闪退的共同崩溃点之一，且同步创建无任何兜底），改为
 * SurfaceView + 自绘极简控制器；onCreate 全程 try/catch，任何初始化或
 * 播放异常都显示中文错误页并可返回，绝不闪退。
 */
class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var progressJob: Job? = null
    private var embyItemId: String? = null
    private var api: EmbyApi? = null
    private var reportedStart = false
    private var isLive = false
    // 直播重连状态
    private var channelUrls: ArrayList<String>? = null
    private var channelNames: ArrayList<String>? = null
    private var liveRetryCount = 0
    // v0.4：当前频道是否正在用备用源（仅对有备用源的频道有效，换台重置回主源）
    private var usingBackupSource = false
    private var reconnectJob: Job? = null
    private var bufferingSinceMs = 0L
    private lateinit var retryLayout: LinearLayout

    private lateinit var titleView: TextView
    private lateinit var statusView: TextView
    private lateinit var buffering: ProgressBar
    private lateinit var playPauseBtn: Button
    private lateinit var seekBar: SeekBar
    private lateinit var timeView: TextView
    private var seeking = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateProgressUi()
            uiHandler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            initPlayer()
        } catch (e: Throwable) {
            CrashLog.record(this, "PlayerActivity.onCreate", e)
            showErrorScreen(
                "播放器初始化失败",
                "很抱歉，播放器没能启动。\n\n错误：${e.javaClass.simpleName}: ${e.message ?: "未知"}\n\n" +
                    "请返回重试；如果一直出现，把这段提示发给开发者排查。"
            )
        }
    }

    private fun initPlayer() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        val store = SessionStore(this)
        api = EmbyApi(store)

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val directUrl = intent.getStringExtra(EXTRA_URL)
        embyItemId = intent.getStringExtra(EXTRA_ITEM_ID)
        val startPositionMs = intent.getLongExtra(EXTRA_START_MS, 0L).coerceAtLeast(0L)
        val channelUrls = intent.getStringArrayListExtra(EXTRA_CHANNEL_URLS)
        val channelNames = intent.getStringArrayListExtra(EXTRA_CHANNEL_NAMES)
        this.channelUrls = channelUrls
        this.channelNames = channelNames
        val channelIndex = intent.getIntExtra(EXTRA_CHANNEL_INDEX, -1)
        isLive = !channelUrls.isNullOrEmpty() && channelIndex in channelUrls.indices

        // ---- 自绘 UI ----
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val surface = SurfaceView(this)
        root.addView(
            surface,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        buffering = ProgressBar(this).apply { visibility = View.VISIBLE }
        root.addView(
            buffering,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        statusView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(48, 24, 48, 24)
            visibility = View.GONE
        }
        root.addView(
            statusView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        retryLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        retryLayout.addView(Button(this).apply {
            text = "重试"
            setOnClickListener {
                // 手动重试从主源重新开始
                liveRetryCount = 0
                usingBackupSource = false
                reconnectLive(immediate = true)
            }
        })
        retryLayout.addView(Button(this).apply {
            text = "换一台"
            setOnClickListener {
                liveRetryCount = 0
                retryLayout.visibility = View.GONE
                switchChannel(1, this@PlayerActivity.channelNames)
            }
        })
        root.addView(
            retryLayout,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply { topMargin = 160 }
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 36, 24, 12)
            setBackgroundColor(0x66000000)
        }
        val backBtn = Button(this).apply {
            text = "‹ 返回"
            setOnClickListener { finish() }
        }
        titleView = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 18f
            maxLines = 1
            setPadding(24, 0, 0, 0)
        }
        topBar.addView(backBtn)
        topBar.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 28)
            setBackgroundColor(0x66000000)
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            visibility = if (isLive) View.GONE else View.VISIBLE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    seeking = false
                    val p = player ?: return
                    val duration = p.duration
                    if (duration > 0 && sb != null) {
                        p.seekTo(duration * sb.progress / 1000)
                    }
                }
            })
        }
        bottomBar.addView(seekBar)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val prevBtn = Button(this).apply {
            text = "⏮ 上一台"
            visibility = if (isLive) View.VISIBLE else View.GONE
            setOnClickListener { switchChannel(-1, channelNames) }
        }
        playPauseBtn = Button(this).apply {
            text = "⏸ 暂停"
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
                updatePlayPauseLabel()
            }
        }
        val nextBtn = Button(this).apply {
            text = "下一台 ⏭"
            visibility = if (isLive) View.VISIBLE else View.GONE
            setOnClickListener { switchChannel(1, channelNames) }
        }
        val speedBtn = Button(this).apply {
            text = "倍速 1.0x"
            visibility = if (isLive) View.GONE else View.VISIBLE
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                val speeds = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
                val current = p.playbackParameters.speed
                val next = speeds[(speeds.indexOfFirst { kotlin.math.abs(it - current) < 0.01f } + 1)
                    .mod(speeds.size)]
                p.setPlaybackSpeed(next)
                text = "倍速 ${next}x"
            }
        }
        timeView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(24, 0, 0, 0)
        }
        controls.addView(prevBtn)
        controls.addView(playPauseBtn)
        controls.addView(nextBtn)
        controls.addView(speedBtn)
        controls.addView(
            timeView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        bottomBar.addView(controls)
        root.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // 点画面切换控制栏显隐
        surface.setOnClickListener {
            val visible = topBar.visibility == View.VISIBLE
            topBar.visibility = if (visible) View.GONE else View.VISIBLE
            bottomBar.visibility = if (visible) View.GONE else View.VISIBLE
            if (!visible) hideSystemBars()
        }
        root.keepScreenOn = true
        setContentView(root)

        // ---- ExoPlayer（保守配置：关扩展解码、限制缓冲） ----
        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
        // 直播源分片大、码率高且播放窗口短（实测约 5 个分片/26 秒），
        // 缓冲策略偏向多囤一点、按时长优先；点播保持原参数不动。
        val loadControl = if (isLive) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(20_000, 60_000, 1_500, 3_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
                .build()
        }
        // 直播请求用常见浏览器 UA、较宽松的读取超时（分片下载慢时不轻易断开）、
        // 允许跨协议重定向。点播走同一 DataSource 不受影响。
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
            )
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(20_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("Accept" to "*/*"))
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpDataSourceFactory)
        if (isLive) {
            // 直播分片偶发 404/超时先在加载层多重试几次（会重新拉播放列表），
            // 不要一次失败就判「源失效」；点播保持默认重试策略。
            mediaSourceFactory.setLoadErrorHandlingPolicy(object :
                DefaultLoadErrorHandlingPolicy() {
                override fun getMinimumLoadableRetryCount(dataType: Int): Int = 8
                override fun getRetryDelayMsFor(
                    loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
                ): Long {
                    val attempt = loadErrorInfo.errorCount.coerceAtLeast(1)
                    return minOf(1_000L * attempt, 4_000L)
                }
            })
        }
        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(DefaultTrackSelector(this))
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .build()
        player = exoPlayer
        exoPlayer.setVideoSurfaceView(surface)

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                CrashLog.record(this@PlayerActivity, "ExoPlayer.onPlayerError", error)
                // 直播错误大多可恢复（分片过期 404、连接被关、限速超时）：
                // 先自动重连，耗尽才提示失效。点播保持原提示逻辑。
                if (isLive && liveRetryCount < MAX_LIVE_RETRIES) {
                    scheduleLiveReconnect()
                    return
                }
                buffering.visibility = View.GONE
                if (isLive) retryLayout.visibility = View.VISIBLE
                val message = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                        if (isLive) {
                            "这个频道多次重连仍播不了（直播源失效或网络太慢），可以点「重试」或换一台试试。"
                        } else {
                            "网络连接失败：请确认 Emby 服务器可达（同一局域网或组网已连接）。"
                        }
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                        "解码失败：该视频编码可能不受本机支持，可尝试在 Emby 里转码播放。"
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                        "播放地址解析失败：源文件或直播流格式异常。"
                    else -> "播放失败：${error.message ?: error.errorCodeName}"
                }
                showStatus(message)
                Toast.makeText(this@PlayerActivity, message, Toast.LENGTH_LONG).show()
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering.visibility =
                    if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_BUFFERING) {
                    if (bufferingSinceMs == 0L) {
                        bufferingSinceMs = android.os.SystemClock.elapsedRealtime()
                    }
                } else {
                    bufferingSinceMs = 0L
                }
                if (state == Player.STATE_READY) {
                    // 成功出画面后重置重连计数，下次断流重新获得完整重试次数
                    if (isLive) {
                        liveRetryCount = 0
                        reconnectJob?.cancel()
                        retryLayout.visibility = View.GONE
                    }
                    statusView.visibility = View.GONE
                    updatePlayPauseLabel()
                    if (embyItemId != null && !reportedStart) {
                        reportedStart = true
                        val posTicks = exoPlayer.currentPosition * 10_000
                        lifecycleScope.launch {
                            runCatching { api?.reportPlaying(embyItemId!!, posTicks) }
                        }
                        startProgressReporting()
                    }
                }
                if (state == Player.STATE_ENDED && !isLive) {
                    showStatus("播放结束")
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseLabel()
            }

            override fun onMediaItemTransition(mediaItem: ExoMediaItem?, reason: Int) {
                val name = mediaItem?.mediaMetadata?.title?.toString()
                if (!name.isNullOrBlank()) titleView.text = name
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                ) {
                    statusView.visibility = View.GONE
                }
            }
        })

        uiHandler.post(tickRunnable)

        when {
            isLive -> {
                exoPlayer.setMediaItems(buildLiveItems(channelIndex), channelIndex, 0L)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
            }

            embyItemId != null -> {
                val itemId = embyItemId!!
                showStatus("正在获取播放地址…")
                lifecycleScope.launch {
                    try {
                        val info = runCatching { api?.playbackInfo(itemId) }
                            .getOrNull() ?: PlaybackInfo(null, emptyList())
                        val url = api?.streamUrl(itemId, info.mediaSourceId).orEmpty()
                        if (url.isBlank() || api?.token.isNullOrBlank()) {
                            showStatus("没有拿到播放地址：请确认已登录 Emby 后重试。")
                            buffering.visibility = View.GONE
                            return@launch
                        }
                        val builder = ExoMediaItem.Builder()
                            .setUri(Uri.parse(url))
                            .setMediaMetadata(
                                androidx.media3.common.MediaMetadata.Builder()
                                    .setTitle(title)
                                    .build()
                            )
                        // 只挂第一条外挂字幕并设为默认，避免多条默认字幕轨冲突
                        val firstSubtitle = info.subtitles.firstOrNull()
                        if (firstSubtitle != null) {
                            val mime = when {
                                firstSubtitle.url.contains(".ass", true) ||
                                    firstSubtitle.url.contains(".ssa", true) -> MimeTypes.TEXT_SSA
                                firstSubtitle.url.contains(".vtt", true) -> MimeTypes.TEXT_VTT
                                else -> MimeTypes.APPLICATION_SUBRIP
                            }
                            runCatching {
                                builder.setSubtitleConfigurations(
                                    listOf(
                                        ExoMediaItem.SubtitleConfiguration.Builder(
                                            Uri.parse(firstSubtitle.url)
                                        )
                                            .setMimeType(mime)
                                            .setLanguage(firstSubtitle.language)
                                            .setLabel(
                                                firstSubtitle.title
                                                    ?: firstSubtitle.language ?: "字幕"
                                            )
                                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                            .build()
                                    )
                                )
                            }
                        }
                        statusView.visibility = View.GONE
                        exoPlayer.setMediaItem(builder.build(), startPositionMs)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = true
                    } catch (e: Throwable) {
                        CrashLog.record(this@PlayerActivity, "playEmbyItem", e)
                        buffering.visibility = View.GONE
                        showStatus("播放准备失败：${e.message ?: e.javaClass.simpleName}\n请返回重试。")
                    }
                }
            }

            !directUrl.isNullOrBlank() -> {
                exoPlayer.setMediaItem(ExoMediaItem.fromUri(Uri.parse(directUrl)), startPositionMs)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
            }

            else -> showStatus("没有可播放的地址，请返回重试。")
        }
    }

    /**
     * v0.4 备用源：按频道名查表生成备用 URL。备用服务器
     * `36.110.54.118:866` 的 id 编排与主源不同（例如 CCTV-5+ 主源 id 6、
     * 备用 id 13；湖南卫视主源 id 32、备用 id 24），且东方卫视、浙江卫视、
     * CGTN 的主源根本不是主源服务器的 `/hls/{id}/` 格式，所以不能按
     * 主源 id 推导，必须按频道名查 [BACKUP_ID_BY_CHANNEL_NAME]。
     * 表中 23 个频道的对应关系已于 2026-12-31 逐个抽帧核验备用源的
     * 真实频道台标；不在表中的频道没有已核验的备用源，返回 null，
     * 行为与 v0.3 一致，不做任何猜测映射。
     */
    private fun backupUrlFor(channelName: String?): String? {
        val name = channelName?.trim()?.replace(Regex("\\s+"), " ") ?: return null
        if (name.isEmpty()) return null
        // 先精确匹配（频道名以 assets/tv-full.m3u 为准）；再做包含容错
        // （如名称带 HD 等后缀），按 key 长度从长到短匹配，且 key 含完整
        // 频道名（如「CCTV-1 综合」），不会把 CCTV-10/11 误配到 CCTV-1，
        // 也不会把「CCTV-5+ 体育赛事」误配到「CCTV-5 体育」。
        val backupId = BACKUP_ID_BY_CHANNEL_NAME[name]
            ?: BACKUP_ID_BY_CHANNEL_NAME.entries
                .sortedByDescending { it.key.length }
                .firstOrNull { name.contains(it.key) }
                ?.value
            ?: return null
        return "http://36.110.54.118:866/hls/$backupId/index.m3u8"
    }

    private fun currentChannelHasBackup(): Boolean {
        val index = player?.currentMediaItemIndex ?: return false
        return backupUrlFor(channelNames?.getOrNull(index)) != null
    }

    private fun buildLiveItems(currentIndex: Int): List<ExoMediaItem> {
        val urls = channelUrls.orEmpty()
        return urls.mapIndexed { index, url ->
            // 只有当前频道在切到备用源时换地址，其余频道始终主源，
            // 这样手动换台天然回到主源优先。
            val effectiveUrl =
                if (index == currentIndex && usingBackupSource) {
                    backupUrlFor(channelNames?.getOrNull(index)) ?: url
                } else {
                    url
                }
            ExoMediaItem.Builder()
                .setUri(Uri.parse(effectiveUrl))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                // 直播配置：贴近直播边缘（窗口短，离边缘太远分片会过期 404），
                // 允许小幅变速追赶/等待，避免掉出播放窗口。
                .setLiveConfiguration(
                    ExoMediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(10_000)
                        .setMinOffsetMs(5_000)
                        .setMaxOffsetMs(20_000)
                        .setMinPlaybackSpeed(0.97f)
                        .setMaxPlaybackSpeed(1.05f)
                        .build()
                )
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(channelNames?.getOrNull(index) ?: "频道 ${index + 1}")
                        .build()
                )
                .build()
        }
    }

    /**
     * 直播自动重连：退避 1s/2s/4s…，重建播放列表强制重新拉取 m3u8。
     * v0.4 备用源切换：有备用源的频道先在当前源重连 2 次，第 3 次起
     * 在主/备源之间轮换（切备用 → 切回主 → 再切备用），总次数仍为
     * v0.3 的 5 次上限；无备用源的频道行为与 v0.3 完全一致。
     */
    private fun scheduleLiveReconnect() {
        if (reconnectJob?.isActive == true) return
        liveRetryCount++
        val delayMs = when (liveRetryCount) {
            1 -> 1_000L
            2 -> 2_000L
            else -> 4_000L
        }
        buffering.visibility = View.VISIBLE
        retryLayout.visibility = View.GONE
        var status = "直播信号中断，正在重连…（第 $liveRetryCount/$MAX_LIVE_RETRIES 次）"
        if (liveRetryCount >= 3 && currentChannelHasBackup()) {
            usingBackupSource = !usingBackupSource
            status = if (usingBackupSource) {
                Toast.makeText(this, "已切换备用源", Toast.LENGTH_SHORT).show()
                "主源信号中断，已切换备用源，正在重连…（第 $liveRetryCount/$MAX_LIVE_RETRIES 次）"
            } else {
                "备用源信号中断，切回主源重连…（第 $liveRetryCount/$MAX_LIVE_RETRIES 次）"
            }
        }
        showStatus(status)
        reconnectJob = lifecycleScope.launch {
            delay(delayMs)
            reconnectLive(immediate = true)
        }
    }

    private fun reconnectLive(immediate: Boolean) {
        val p = player ?: return
        val index = p.currentMediaItemIndex.coerceAtLeast(0)
        bufferingSinceMs = 0L
        buffering.visibility = View.VISIBLE
        retryLayout.visibility = View.GONE
        showStatus(if (usingBackupSource) "已切换备用源，正在重连直播…" else "正在重连直播…")
        runCatching {
            // 重新设置 MediaItems 会重新拉取播放列表，拿到最新分片窗口
            p.setMediaItems(buildLiveItems(index), index, 0L)
            p.prepare()
            p.playWhenReady = true
        }.onFailure {
            CrashLog.record(this, "reconnectLive", it)
            if (liveRetryCount < MAX_LIVE_RETRIES) {
                scheduleLiveReconnect()
            } else {
                buffering.visibility = View.GONE
                retryLayout.visibility = View.VISIBLE
                showStatus("这个频道多次重连仍播不了，可以点「重试」或换一台试试。")
            }
        }
    }

    private fun switchChannel(delta: Int, channelNames: ArrayList<String>?) {
        val p = player ?: return
        val count = p.mediaItemCount
        if (count <= 0) return
        val target = (p.currentMediaItemIndex + delta).mod(count)
        // 手动换台：取消待执行的重连、重置计数，并回到主源优先
        reconnectJob?.cancel()
        liveRetryCount = 0
        val wasUsingBackup = usingBackupSource
        usingBackupSource = false
        bufferingSinceMs = 0L
        retryLayout.visibility = View.GONE
        statusView.visibility = View.GONE
        buffering.visibility = View.VISIBLE
        if (wasUsingBackup) {
            // 播放列表里当前频道嵌的是备用源地址，重建以确保切回主源
            runCatching {
                p.setMediaItems(buildLiveItems(target), target, 0L)
                p.prepare()
            }.onFailure { CrashLog.record(this, "switchChannel", it) }
        } else {
            p.seekTo(target, 0L)
        }
        p.playWhenReady = true
        channelNames?.getOrNull(target)?.let { titleView.text = it }
    }

    private fun updatePlayPauseLabel() {
        if (!::playPauseBtn.isInitialized) return
        playPauseBtn.text = if (player?.isPlaying == true) "⏸ 暂停" else "▶ 播放"
    }

    private fun updateProgressUi() {
        val p = player ?: return
        if (isLive) {
            if (::timeView.isInitialized) timeView.text = "直播中"
            // 长时间卡在 buffering（>10s）视为断流，主动重连一次
            if (p.playbackState == Player.STATE_BUFFERING && bufferingSinceMs > 0L &&
                reconnectJob?.isActive != true &&
                android.os.SystemClock.elapsedRealtime() - bufferingSinceMs > 10_000L
            ) {
                bufferingSinceMs = 0L
                if (liveRetryCount < MAX_LIVE_RETRIES) {
                    scheduleLiveReconnect()
                } else {
                    buffering.visibility = View.GONE
                    retryLayout.visibility = View.VISIBLE
                    showStatus("直播长时间无信号，可以点「重试」或换一台试试。")
                }
            }
            return
        }
        val duration = p.duration
        val position = p.currentPosition.coerceAtLeast(0L)
        if (::timeView.isInitialized) {
            timeView.text = "${formatMs(position)} / ${formatMs(duration.coerceAtLeast(0L))}"
        }
        if (::seekBar.isInitialized && !seeking && duration > 0) {
            seekBar.progress = (position * 1000 / duration).toInt().coerceIn(0, 1000)
        }
    }

    private fun formatMs(ms: Long): String {
        val totalSeconds = ms / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun showStatus(message: String) {
        if (!::statusView.isInitialized) return
        statusView.text = message
        statusView.visibility = View.VISIBLE
    }

    private fun showErrorScreen(title: String, message: String) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B1220.toInt())
            setPadding(56, 56, 56, 56)
        }
        layout.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = message
            setTextColor(0xFFC9D6EA.toInt())
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 40)
        })
        layout.addView(Button(this).apply {
            text = "返回"
            setOnClickListener { finish() }
        })
        setContentView(layout)
    }

    private fun startProgressReporting() {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (true) {
                delay(10_000)
                val p = player ?: break
                val itemId = embyItemId ?: break
                runCatching {
                    api?.reportProgress(itemId, p.currentPosition * 10_000, !p.isPlaying)
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        runCatching { player?.pause() }
    }

    override fun onDestroy() {
        reconnectJob?.cancel()
        uiHandler.removeCallbacks(tickRunnable)
        val p = player
        val itemId = embyItemId
        if (p != null && itemId != null && reportedStart) {
            val posTicks = runCatching { p.currentPosition * 10_000 }.getOrDefault(0L)
            Thread {
                runCatching {
                    kotlinx.coroutines.runBlocking { api?.reportStopped(itemId, posTicks) }
                }
            }.start()
        }
        progressJob?.cancel()
        runCatching { p?.release() }
        player = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                window.insetsController?.let { controller ->
                    controller.hide(
                        WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                    )
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    )
            }
        }
    }

    companion object {
        private const val MAX_LIVE_RETRIES = 5
        // 频道名 → 备用服务器 36.110.54.118:866 的 id，备用 URL 为
        // http://36.110.54.118:866/hls/{id}/index.m3u8。
        // 2026-12-31 逐个抽帧核验备用源真实频道台标后确认，共 23 个频道；
        // 频道名以 assets/tv-full.m3u 为准。不在表中的频道无已核验备用源。
        private val BACKUP_ID_BY_CHANNEL_NAME = mapOf(
            "CCTV-1 综合" to 1,
            "CCTV-2 财经" to 2,
            "CCTV-3 综艺" to 3,
            "CCTV-4 中文国际" to 4,
            "CCTV-5 体育" to 5,
            "CCTV-5+ 体育赛事" to 13,
            "CCTV-6 电影" to 6,
            "CCTV-7 国防军事" to 7,
            "CCTV-8 电视剧" to 8,
            "CCTV-9 纪录" to 9,
            "CCTV-10 科教" to 10,
            "CCTV-12 社会与法" to 11,
            "CCTV-14 少儿" to 12,
            "CGTN 英语" to 17,
            "东方卫视" to 28,
            "湖南卫视" to 24,
            "浙江卫视" to 29,
            "江苏卫视" to 27,
            "北京卫视" to 14,
            "广东卫视" to 32,
            "深圳卫视" to 26,
            "山东卫视" to 33,
            "湖北卫视" to 30
        )
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URL = "url"
        private const val EXTRA_ITEM_ID = "itemId"
        private const val EXTRA_START_MS = "startMs"
        private const val EXTRA_CHANNEL_URLS = "channelUrls"
        private const val EXTRA_CHANNEL_NAMES = "channelNames"
        private const val EXTRA_CHANNEL_INDEX = "channelIndex"

        fun playEmbyItem(context: Context, item: MediaItem) {
            runCatching {
                val intent = Intent(context, PlayerActivity::class.java).apply {
                    putExtra(EXTRA_TITLE, item.name)
                    putExtra(EXTRA_ITEM_ID, item.id)
                    putExtra(EXTRA_START_MS, item.resumeTicks / 10_000)
                }
                context.startActivity(intent)
            }.onFailure {
                Toast.makeText(context, "打开播放器失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }

        fun playChannels(context: Context, channels: List<Channel>, index: Int) {
            runCatching {
                require(index in channels.indices) { "频道不存在" }
                val intent = Intent(context, PlayerActivity::class.java).apply {
                    putExtra(EXTRA_TITLE, channels[index].name)
                    putStringArrayListExtra(
                        EXTRA_CHANNEL_URLS,
                        ArrayList(channels.map { it.url })
                    )
                    putStringArrayListExtra(
                        EXTRA_CHANNEL_NAMES,
                        ArrayList(channels.map { it.name })
                    )
                    putExtra(EXTRA_CHANNEL_INDEX, index)
                }
                context.startActivity(intent)
            }.onFailure {
                Toast.makeText(context, "打开直播失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
