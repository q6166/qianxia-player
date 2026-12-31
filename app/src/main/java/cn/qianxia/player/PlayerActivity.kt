package cn.qianxia.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var progressJob: Job? = null
    private var embyItemId: String? = null
    private var api: EmbyApi? = null
    private var reportedStart = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        val store = SessionStore(this)
        api = EmbyApi(store)

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val directUrl = intent.getStringExtra(EXTRA_URL)
        embyItemId = intent.getStringExtra(EXTRA_ITEM_ID)
        val startPositionMs = intent.getLongExtra(EXTRA_START_MS, 0L)
        val channelUrls = intent.getStringArrayListExtra(EXTRA_CHANNEL_URLS)
        val channelNames = intent.getStringArrayListExtra(EXTRA_CHANNEL_NAMES)
        val channelIndex = intent.getIntExtra(EXTRA_CHANNEL_INDEX, -1)

        val playerView = PlayerView(this).apply {
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            keepScreenOn = true
        }
        setContentView(playerView)

        val exoPlayer = ExoPlayer.Builder(this).build()
        player = exoPlayer
        playerView.player = exoPlayer

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val message = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        "网络连接失败：请确认 Emby 服务器可达，或直播源暂时不可用。"
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                        "解码失败：该视频编码可能不受本机支持，可尝试在 Emby 里转码播放。"
                    else -> "播放失败：${error.message ?: error.errorCodeName}"
                }
                Toast.makeText(this@PlayerActivity, message, Toast.LENGTH_LONG).show()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && embyItemId != null && !reportedStart) {
                    reportedStart = true
                    val posTicks = exoPlayer.currentPosition * 10_000
                    lifecycleScope.launch { api?.reportPlaying(embyItemId!!, posTicks) }
                    startProgressReporting()
                }
            }
        })

        if (!channelUrls.isNullOrEmpty() && channelIndex >= 0) {
            // 直播模式：把全部频道做成播放列表，控制器上下集即切台
            val items = channelUrls.mapIndexed { index, url ->
                ExoMediaItem.Builder()
                    .setUri(Uri.parse(url))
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
            if (title.isNotBlank()) {
                Toast.makeText(this, title, Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (embyItemId != null) {
            val itemId = embyItemId!!
            lifecycleScope.launch {
                val info = api?.playbackInfo(itemId) ?: PlaybackInfo(null, emptyList())
                val url = api?.streamUrl(itemId, info.mediaSourceId).orEmpty()
                val builder = ExoMediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setMediaMetadata(
                        androidx.media3.common.MediaMetadata.Builder().setTitle(title).build()
                    )
                if (info.subtitles.isNotEmpty()) {
                    val subtitleConfigs = info.subtitles.map { sub ->
                        val mime = when {
                            sub.url.contains(".ass", true) || sub.url.contains(".ssa", true) ->
                                MimeTypes.TEXT_SSA
                            sub.url.contains(".vtt", true) -> MimeTypes.TEXT_VTT
                            else -> MimeTypes.APPLICATION_SUBRIP
                        }
                        ExoMediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                            .setMimeType(mime)
                            .setLanguage(sub.language)
                            .setLabel(sub.title ?: sub.language ?: "字幕")
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build()
                    }
                    builder.setSubtitleConfigurations(subtitleConfigs)
                }
                exoPlayer.setMediaItem(builder.build(), startPositionMs)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
            }
            return
        }

        if (!directUrl.isNullOrBlank()) {
            exoPlayer.setMediaItem(ExoMediaItem.fromUri(Uri.parse(directUrl)), startPositionMs)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        } else {
            Toast.makeText(this, "没有可播放的地址", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun startProgressReporting() {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (true) {
                delay(10_000)
                val p = player ?: break
                val itemId = embyItemId ?: break
                api?.reportProgress(itemId, p.currentPosition * 10_000, !p.isPlaying)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        val p = player
        val itemId = embyItemId
        if (p != null && itemId != null && reportedStart) {
            val posTicks = p.currentPosition * 10_000
            // 用独立协程尽力上报停止，Activity 销毁后 lifecycleScope 会取消，
            // 因此这里直接在后台线程同步发一次
            Thread {
                try {
                    kotlinx.coroutines.runBlocking {
                        api?.reportStopped(itemId, posTicks)
                    }
                } catch (e: Exception) {
                    // 忽略
                }
            }.start()
        }
        progressJob?.cancel()
        player?.release()
        player = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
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

    companion object {
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URL = "url"
        private const val EXTRA_ITEM_ID = "itemId"
        private const val EXTRA_START_MS = "startMs"
        private const val EXTRA_CHANNEL_URLS = "channelUrls"
        private const val EXTRA_CHANNEL_NAMES = "channelNames"
        private const val EXTRA_CHANNEL_INDEX = "channelIndex"

        fun playEmbyItem(context: Context, item: MediaItem) {
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_TITLE, item.name)
                putExtra(EXTRA_ITEM_ID, item.id)
                putExtra(EXTRA_START_MS, item.resumeTicks / 10_000)
            }
            context.startActivity(intent)
        }

        fun playChannels(context: Context, channels: List<Channel>, index: Int) {
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_TITLE, channels.getOrNull(index)?.name.orEmpty())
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
        }
    }
}
