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
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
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
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 1_500, 3_000)
            .build()
        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(DefaultTrackSelector(this))
            .setLoadControl(loadControl)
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
                buffering.visibility = View.GONE
                val message = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                        if (isLive) {
                            "这个频道暂时播不了（直播源失效或网络不通），可以切到其他频道试试。"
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
                if (state == Player.STATE_READY) {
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
                statusView.visibility = View.GONE
            }
        })

        uiHandler.post(tickRunnable)

        when {
            isLive -> {
                val items = channelUrls!!.mapIndexed { index, url ->
                    ExoMediaItem.Builder()
                        .setUri(Uri.parse(url))
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .setMediaMetadata(
                            androidx.media3.common.MediaMetadata.Builder()
                                .setTitle(channelNames?.getOrNull(index) ?: "频道 ${index + 1}")
                                .build()
                        )
                        .build()
                }
                exoPlayer.setMediaItems(items, channelIndex, 0L)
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

    private fun switchChannel(delta: Int, channelNames: ArrayList<String>?) {
        val p = player ?: return
        val count = p.mediaItemCount
        if (count <= 0) return
        val target = (p.currentMediaItemIndex + delta).mod(count)
        statusView.visibility = View.GONE
        buffering.visibility = View.VISIBLE
        p.seekTo(target, 0L)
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
