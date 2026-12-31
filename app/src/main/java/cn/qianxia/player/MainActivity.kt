package cn.qianxia.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private val Bg = Color(0xFF0B1220)
private val BgGreen = Color(0xFF101A17)
private val CardBg = Color(0xFF16213A)
private val CardBg2 = Color(0xFF1B2A4A)
private val Accent = Color(0xFF3B82F6)
private val AccentGreen = Color(0xFF22C55E)
private val TextMain = Color(0xFFF3F6FC)
private val TextSub = Color(0xFF9FB0C9)

enum class Tab(val label: String) {
    Explore("探索"),
    Live("直播"),
    Library("资源"),
    Settings("设置")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        // 图片缓存：海报/台标落盘缓存，弱网与二次打开明显更快；
        // 不严格遵循服务器缓存头（Emby 图片常无缓存头）
        runCatching {
            Coil.setImageLoader(
                ImageLoader.Builder(this)
                    .memoryCache {
                        MemoryCache.Builder(this).maxSizePercent(0.25).build()
                    }
                    .diskCache {
                        DiskCache.Builder()
                            .directory(cacheDir.resolve("image_cache"))
                            .maxSizeBytes(150L * 1024 * 1024)
                            .build()
                    }
                    .respectCacheHeaders(false)
                    .crossfade(true)
                    .build()
            )
        }
        val store = SessionStore(this)
        val api = EmbyApi(store)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Bg,
                    surface = CardBg,
                    primary = Accent,
                    onBackground = TextMain,
                    onSurface = TextMain
                )
            ) {
                AppRoot(store, api)
            }
        }
    }
}

@Composable
fun AppRoot(store: SessionStore, api: EmbyApi) {
    var tab by remember { mutableStateOf(Tab.Explore) }
    var detailItem by remember { mutableStateOf<MediaItem?>(null) }
    var loggedIn by remember { mutableStateOf(store.token != null && store.userId != null) }
    var showSearch by remember { mutableStateOf(false) }

    if (detailItem != null) {
        DetailScreen(
            api = api,
            item = detailItem!!,
            onBack = { detailItem = null },
            onOpenItem = { detailItem = it }
        )
        return
    }

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            NavigationBar(
                containerColor = Color(0xE6111C33),
                tonalElevation = 0.dp
            ) {
                val tabs = listOf(
                    Tab.Explore to Icons.Filled.Explore,
                    Tab.Live to Icons.Filled.LiveTv,
                    Tab.Library to Icons.Filled.VideoLibrary,
                    Tab.Settings to Icons.Filled.Settings
                )
                tabs.forEach { (t, icon) ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; showSearch = false },
                        icon = { Icon(icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = Color.White,
                            unselectedIconColor = TextSub,
                            unselectedTextColor = TextSub,
                            indicatorColor = Accent
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Brush.verticalGradient(listOf(BgGreen, Bg)))
        ) {
            when {
                showSearch -> SearchScreen(
                    api = api,
                    loggedIn = loggedIn,
                    onBack = { showSearch = false },
                    onOpenItem = { detailItem = it }
                )
                tab == Tab.Explore -> ExploreScreen(
                    api = api,
                    loggedIn = loggedIn,
                    onGoSettings = { tab = Tab.Settings },
                    onSearch = { showSearch = true },
                    onOpenItem = { detailItem = it }
                )
                tab == Tab.Live -> LiveScreen()
                tab == Tab.Library -> LibraryScreen(
                    api = api,
                    loggedIn = loggedIn,
                    onGoSettings = { tab = Tab.Settings },
                    onOpenItem = { detailItem = it }
                )
                tab == Tab.Settings -> SettingsScreen(
                    store = store,
                    api = api,
                    loggedIn = loggedIn,
                    onLoginStateChanged = { loggedIn = it }
                )
            }
        }
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(
        text = title,
        color = TextMain,
        fontSize = 19.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
    )
}

@Composable
fun LoadingBox() {
    Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Accent)
    }
}

/** 骨架占位：数据未到时先把海报墙版式撑出来，避免整页转圈。 */
@Composable
fun PosterSkeletonRow() {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(6) {
            Column(Modifier.width(120.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardBg2)
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth(0.8f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(CardBg2)
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .fillMaxWidth(0.5f)
                        .height(11.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(CardBg)
                )
            }
        }
    }
}

@Composable
fun HeroSkeleton() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .aspectRatio(16f / 10f)
            .clip(RoundedCornerShape(20.dp))
            .background(CardBg2),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(color = Accent)
    }
}

@Composable
fun ErrorCard(message: String, onRetry: (() -> Unit)? = null) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CardBg),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(16.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(message, color = TextMain, fontSize = 15.sp)
            if (onRetry != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

@Composable
fun PosterCard(api: EmbyApi, item: MediaItem, width: Int = 120, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(width.dp).clickable { onClick() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(CardBg2)
        ) {
            // 标题先行：图片未到时先显示片名首字占位，海报墙骨架立即可见
            Text(
                item.name.take(1),
                color = TextSub,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center)
            )
            AsyncImage(
                model = api.imageUrl(item.id, "Primary", 300),
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            val percent = item.playedPercent
            if (percent != null && percent > 0.0 && percent < 100.0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth((percent / 100.0).toFloat().coerceIn(0.02f, 1f))
                        .height(4.dp)
                        .background(AccentGreen)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            item.name,
            color = TextMain,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val sub = listOfNotNull(
            item.year?.toString(),
            item.rating?.let { "★ %.1f".format(it) }
        ).joinToString(" · ")
        if (sub.isNotBlank()) {
            Text(sub, color = TextSub, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
fun ExploreScreen(
    api: EmbyApi,
    loggedIn: Boolean,
    onGoSettings: () -> Unit,
    onSearch: () -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    if (!loggedIn) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("浅夏影院", color = TextMain, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text(
                "先连接你的 Emby 服务器，就能在这里看影视库和继续观看。直播频道不用登录也能看。",
                color = TextSub, fontSize = 16.sp
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onGoSettings,
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                shape = RoundedCornerShape(24.dp)
            ) { Text("去设置页登录") }
        }
        return
    }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var resume by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var latest by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var reloadKey by remember { mutableStateOf(0) }

    LaunchedEffect(reloadKey) {
        loading = true
        error = null
        try {
            // 渐进加载：两个区块并行请求，谁先回来谁先渲染，不互相等待
            coroutineScope {
                val resumeJob = launch {
                    resume = try { api.resume() } catch (e: Exception) { emptyList() }
                }
                val latestJob = launch {
                    latest = try {
                        val result = api.latest()
                        if (result.isEmpty()) api.latestFallback() else result
                    } catch (e: Exception) {
                        try { api.latestFallback() } catch (e2: Exception) { emptyList() }
                    }
                }
                resumeJob.join()
                latestJob.join()
            }
        } catch (e: Exception) {
            error = e.message ?: "加载失败"
        } finally {
            loading = false
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "探索",
                    color = TextMain,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onSearch,
                    modifier = Modifier.clip(CircleShape).background(CardBg)
                ) {
                    Icon(Icons.Filled.Search, contentDescription = "搜索", tint = TextMain)
                }
            }
        }

        if (error != null && resume.isEmpty() && latest.isEmpty()) {
            item { ErrorCard(error!!) { reloadKey++ } }
        } else {
            // 首屏骨架先行，数据到了逐块替换
            if (latest.isNotEmpty()) {
                item {
                    HeroCarousel(api = api, items = latest.take(5), onOpenItem = onOpenItem)
                }
            } else if (loading) {
                item { HeroSkeleton() }
            }
            if (resume.isNotEmpty()) {
                item { SectionTitle("继续观看") }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(resume) { item ->
                            PosterCard(api, item, width = 150) { onOpenItem(item) }
                        }
                    }
                }
            } else if (loading) {
                item { SectionTitle("继续观看") }
                item { PosterSkeletonRow() }
            }
            if (latest.isNotEmpty()) {
                item { SectionTitle("最新添加") }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(latest) { item ->
                            PosterCard(api, item) { onOpenItem(item) }
                        }
                    }
                }
            } else if (loading) {
                item { SectionTitle("最新添加") }
                item { PosterSkeletonRow() }
            }
            if (!loading && resume.isEmpty() && latest.isEmpty()) {
                item {
                    ErrorCard("影视库里暂时没有可显示的电影或剧集，请确认 Emby 已完成扫描。") {
                        reloadKey++
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeroCarousel(api: EmbyApi, items: List<MediaItem>, onOpenItem: (MediaItem) -> Unit) {
    if (items.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { items.size })
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .aspectRatio(16f / 10f)
            .clip(RoundedCornerShape(20.dp))
            .background(CardBg2)
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val item = items[page]
            Box(
                modifier = Modifier.fillMaxSize().clickable { onOpenItem(item) }
            ) {
                AsyncImage(
                    model = api.imageUrl(item.id, "Backdrop", 720),
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xCC050A14))
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(18.dp)
                ) {
                    Text(
                        item.name,
                        color = Color.White,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = listOfNotNull(
                        item.year?.toString(),
                        item.rating?.let { "★ %.1f".format(it) },
                        if (item.type == "Series") "剧集" else "电影"
                    ).joinToString(" · ")
                    Text(meta, color = Color(0xFFD6E2F2), fontSize = 14.sp)
                    if (!item.overview.isNullOrBlank()) {
                        Text(
                            item.overview,
                            color = Color(0xFFB9C7DE),
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items.indices.forEach { index ->
                Box(
                    modifier = Modifier
                        .size(if (index == pagerState.currentPage) 18.dp else 7.dp, 7.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (index == pagerState.currentPage) Color.White
                            else Color(0x66FFFFFF)
                        )
                )
            }
        }
    }
}

@Composable
fun LiveScreen() {
    val context = LocalContext.current
    var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var group by remember { mutableStateOf("央视") }

    LaunchedEffect(Unit) {
        channels = try {
            val content = context.assets.open("tv-full.m3u").bufferedReader().use { it.readText() }
            parseM3u(content)
        } catch (e: Exception) {
            emptyList()
        }
    }

    val groups = channels.map { it.group }.distinct()
    val shown = channels.filter { it.group == group }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "电视直播",
                color = TextMain,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text("${channels.size} 个频道", color = TextSub, fontSize = 14.sp)
        }
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            groups.forEach { g ->
                val selected = g == group
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (selected) Accent else CardBg)
                        .clickable { group = g }
                        .padding(horizontal = 18.dp, vertical = 9.dp)
                ) {
                    Text(g, color = if (selected) Color.White else TextSub, fontSize = 15.sp)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (channels.isEmpty()) {
            LoadingBox()
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(shown) { channel ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CardBg),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.clickable {
                            val index = channels.indexOf(channel)
                            PlayerActivity.playChannels(context, channels, index)
                        }
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF0E1830)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (channel.logo != null) {
                                    AsyncImage(
                                        model = channel.logo,
                                        contentDescription = channel.name,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize().padding(8.dp)
                                    )
                                } else {
                                    Icon(
                                        Icons.Filled.LiveTv,
                                        contentDescription = null,
                                        tint = TextSub,
                                        modifier = Modifier.size(36.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                channel.name,
                                color = TextMain,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(
    api: EmbyApi,
    loggedIn: Boolean,
    onGoSettings: () -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    if (!loggedIn) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("资源", color = TextMain, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text("登录 Emby 后，这里会显示你的影视库。", color = TextSub, fontSize = 16.sp)
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onGoSettings,
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                shape = RoundedCornerShape(24.dp)
            ) { Text("去登录") }
        }
        return
    }

    var views by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedView by remember { mutableStateOf<MediaItem?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }
    val items = remember { mutableStateListOf<MediaItem>() }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reloadKey) {
        loading = true
        error = null
        try {
            views = api.views().filter {
                it.collectionType == null ||
                    it.collectionType in listOf("movies", "tvshows", "mixed", "homevideos")
            }
            if (selectedView == null && views.isNotEmpty()) {
                selectedView = views.first()
            }
        } catch (e: Exception) {
            error = e.message ?: "加载影视库失败"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedView?.id, reloadKey) {
        val view = selectedView ?: return@LaunchedEffect
        items.clear()
        hasMore = true
        loadingMore = true
        try {
            // 渐进加载：先拿首屏 24 条把海报墙显示出来，
            // 再后台补齐到 60 条，用户不用等整页数据。
            val first = api.libraryItems(view.id, 0, 24)
            items.addAll(first)
            hasMore = first.size >= 24
            if (first.size >= 24) {
                val rest = api.libraryItems(view.id, items.size, 36)
                // 期间用户可能已切换影视库，避免把旧库条目混进来
                if (selectedView?.id == view.id) {
                    items.addAll(rest)
                    hasMore = rest.size >= 36
                }
            }
        } catch (e: Exception) {
            if (items.isEmpty()) error = e.message ?: "加载内容失败"
        } finally {
            loadingMore = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            "资源",
            color = TextMain,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(16.dp)
        )
        if (loading) {
            LoadingBox()
        } else if (error != null) {
            ErrorCard(error!!) { reloadKey++ }
        } else {
            if (views.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(views) { view ->
                        val selected = view.id == selectedView?.id
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (selected) Accent else CardBg)
                                .clickable { selectedView = view }
                                .padding(horizontal = 18.dp, vertical = 9.dp)
                        ) {
                            Text(
                                view.name,
                                color = if (selected) Color.White else TextSub,
                                fontSize = 15.sp
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (items.isEmpty() && loadingMore) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(12) {
                        Column {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(CardBg2)
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth(0.8f)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(CardBg2)
                            )
                        }
                    }
                }
            } else if (items.isEmpty() && !loadingMore) {
                ErrorCard("这个影视库里没有电影或剧集。")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(items) { item ->
                        PosterCard(api, item, width = 110) { onOpenItem(item) }
                    }
                    if (hasMore) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(CardBg)
                                    .clickable(enabled = !loadingMore) {
                                        val view = selectedView ?: return@clickable
                                        loadingMore = true
                                        scope.launch {
                                            try {
                                                val more = api.libraryItems(
                                                    view.id, items.size, 60
                                                )
                                                items.addAll(more)
                                                hasMore = more.size >= 60
                                            } catch (e: Exception) {
                                                error = e.message
                                            } finally {
                                                loadingMore = false
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (loadingMore) {
                                    CircularProgressIndicator(color = Accent)
                                } else {
                                    Text("加载更多", color = TextMain, fontSize = 15.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    api: EmbyApi,
    loggedIn: Boolean,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("搜索", color = TextMain) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = TextMain
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("片名、剧名…", color = TextSub) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextMain,
                    unfocusedTextColor = TextMain,
                    focusedBorderColor = Accent,
                    unfocusedBorderColor = CardBg2,
                    focusedContainerColor = CardBg,
                    unfocusedContainerColor = CardBg
                )
            )
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = {
                    if (!loggedIn) {
                        error = "请先在设置页登录 Emby。"
                        return@Button
                    }
                    if (query.isBlank()) return@Button
                    loading = true
                    error = null
                    searched = true
                    scope.launch {
                        try {
                            results = api.search(query.trim())
                        } catch (e: Exception) {
                            error = e.message ?: "搜索失败"
                        } finally {
                            loading = false
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
                shape = RoundedCornerShape(16.dp)
            ) { Text("搜索") }
        }
        Spacer(Modifier.height(12.dp))
        when {
            loading -> LoadingBox()
            error != null -> ErrorCard(error!!)
            searched && results.isEmpty() -> ErrorCard("没有找到「$query」相关的内容。")
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(results) { item ->
                        PosterCard(api, item, width = 110) { onOpenItem(item) }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    store: SessionStore,
    api: EmbyApi,
    loggedIn: Boolean,
    onLoginStateChanged: (Boolean) -> Unit
) {
    var server by remember { mutableStateOf(store.server) }
    var username by remember { mutableStateOf(store.username) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp)
    ) {
        item {
            Text("设置", color = TextMain, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                if (loggedIn) "已登录 Emby，下次打开免登录。" else "连接你的 Emby 服务器开始看片。",
                color = TextSub, fontSize = 15.sp
            )
            Spacer(Modifier.height(22.dp))
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardBg),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("Emby 服务器", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(14.dp))
                    SettingsField("服务器地址", server) { server = it }
                    Spacer(Modifier.height(12.dp))
                    SettingsField("用户名", username) { username = it }
                    Spacer(Modifier.height(12.dp))
                    SettingsField("密码", password, isPassword = true) { password = it }
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = {
                            if (username.isBlank()) {
                                message = "请填写 Emby 用户名。"
                                isError = true
                                return@Button
                            }
                            busy = true
                            message = null
                            scope.launch {
                                try {
                                    api.login(server, username.trim(), password)
                                    password = ""
                                    message = "登录成功，可以去探索页看片了。"
                                    isError = false
                                    onLoginStateChanged(true)
                                } catch (e: Exception) {
                                    message = e.message ?: "登录失败"
                                    isError = true
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = Accent),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        } else {
                            Text(if (loggedIn) "重新登录" else "登录", fontSize = 16.sp)
                        }
                    }
                    if (loggedIn) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                store.clearLogin()
                                message = "已退出登录。"
                                isError = false
                                onLoginStateChanged(false)
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) { Text("退出登录", color = TextMain) }
                    }
                    if (message != null) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            message!!,
                            color = if (isError) Color(0xFFFF8A80) else AccentGreen,
                            fontSize = 15.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CardBg),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("说明", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    val lastCrash = CrashLog.last(LocalContext.current)
                    if (lastCrash != null) {
                        Text(
                            "最近一次异常记录（发给开发者可帮助排查）：\n$lastCrash",
                            color = Color(0xFFFF8A80), fontSize = 12.sp, lineHeight = 17.sp
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Text(
                        "• 服务器地址示例：局域网 http://192.168.1.10:8096，外网可用 ZeroTier/Tailscale 地址或域名。\n" +
                            "• 密码只用于登录，不会保存在 App 里；只保存登录令牌。\n" +
                            "• 直播频道已内置 54 个台，不用登录就能看，播放时用控制器上下集按钮切台。",
                        color = TextSub, fontSize = 14.sp, lineHeight = 22.sp
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsField(
    label: String,
    value: String,
    isPassword: Boolean = false,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = TextSub) },
        singleLine = true,
        visualTransformation = if (isPassword) {
            PasswordVisualTransformation()
        } else {
            androidx.compose.ui.text.input.VisualTransformation.None
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextMain,
            unfocusedTextColor = TextMain,
            focusedBorderColor = Accent,
            unfocusedBorderColor = CardBg2,
            focusedContainerColor = Color(0xFF101C33),
            unfocusedContainerColor = Color(0xFF101C33)
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    api: EmbyApi,
    item: MediaItem,
    onBack: () -> Unit,
    onOpenItem: (MediaItem) -> Unit
) {
    val context = LocalContext.current
    var detail by remember(item.id) { mutableStateOf(item) }
    var seasons by remember(item.id) { mutableStateOf<List<MediaItem>>(emptyList()) }
    var selectedSeason by remember(item.id) { mutableStateOf<MediaItem?>(null) }
    var episodes by remember(item.id) { mutableStateOf<List<MediaItem>>(emptyList()) }
    var loading by remember(item.id) { mutableStateOf(true) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(item.id) {
        loading = true
        error = null
        try {
            if (item.type == "Series") {
                coroutineScope {
                    val detailDeferred = async { api.itemDetail(item.id) }
                    val seasonsDeferred = async {
                        try { api.seasons(item.id) } catch (e: Exception) { emptyList() }
                    }
                    detail = detailDeferred.await()
                    seasons = seasonsDeferred.await()
                }
                if (seasons.isNotEmpty()) {
                    selectedSeason = seasons.first()
                }
            } else {
                detail = api.itemDetail(item.id)
            }
        } catch (e: Exception) {
            error = e.message ?: "加载详情失败"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedSeason?.id) {
        val season = selectedSeason ?: return@LaunchedEffect
        try {
            episodes = api.episodes(detail.id, season.id)
        } catch (e: Exception) {
            error = e.message ?: "加载剧集失败"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgGreen, Bg)))
    ) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 10f)
                        .background(CardBg2)
                ) {
                    AsyncImage(
                        model = api.imageUrl(detail.id, "Backdrop", 720),
                        contentDescription = detail.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0x66000000), Color.Transparent, Color(0xE6050A14))
                                )
                            )
                    )
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .padding(14.dp)
                            .clip(CircleShape)
                            .background(Color(0x66000000))
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = Color.White
                        )
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(20.dp)
                    ) {
                        Text(
                            detail.name,
                            color = Color.White,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val meta = listOfNotNull(
                            detail.year?.toString(),
                            detail.rating?.let { "★ %.1f".format(it) },
                            formatRuntime(detail.runtimeTicks),
                            when (detail.type) {
                                "Series" -> "剧集"
                                "Episode" -> detail.seriesName
                                else -> "电影"
                            }
                        ).joinToString(" · ")
                        Text(meta, color = Color(0xFFD6E2F2), fontSize = 15.sp)
                    }
                }
            }

            item {
                Column(Modifier.padding(20.dp)) {
                    if (detail.type != "Series") {
                        Button(
                            onClick = { PlayerActivity.playEmbyItem(context, detail) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                            shape = RoundedCornerShape(26.dp),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Color.Black
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (detail.resumeTicks > 0) "继续播放" else "播放",
                                color = Color.Black,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    // 详情渐进填充：先显示已有海报/标题/年份，
                    // 简介与季/集后台加载后补上，不整页等待。
                    if (!detail.overview.isNullOrBlank()) {
                        Text(
                            detail.overview!!,
                            color = TextSub,
                            fontSize = 15.sp,
                            lineHeight = 23.sp
                        )
                    } else if (loading) {
                        Column {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(CardBg2)
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth(0.7f)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(CardBg2)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text("正在加载详情…", color = TextSub, fontSize = 13.sp)
                        }
                    }
                    if (error != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(error!!, color = Color(0xFFFF8A80), fontSize = 15.sp)
                    }
                }
            }

            if (detail.type == "Series" && seasons.isEmpty() && loading) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        repeat(3) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier
                                        .width(140.dp)
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(CardBg2)
                                )
                                Spacer(Modifier.width(14.dp))
                                Column {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(0.6f)
                                            .height(15.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(CardBg2)
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Box(
                                        Modifier
                                            .fillMaxWidth(0.4f)
                                            .height(12.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(CardBg)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (detail.type == "Series" && seasons.isNotEmpty()) {
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(seasons) { season ->
                            val selected = season.id == selectedSeason?.id
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (selected) Accent else CardBg)
                                    .clickable { selectedSeason = season }
                                    .padding(horizontal = 18.dp, vertical = 9.dp)
                            ) {
                                Text(
                                    season.name,
                                    color = if (selected) Color.White else TextSub,
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                items(episodes) { episode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenItem(episode) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(140.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CardBg2)
                        ) {
                            AsyncImage(
                                model = api.imageUrl(episode.id, "Primary", 360),
                                contentDescription = episode.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x66000000))
                                    .padding(6.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            val title = buildString {
                                episode.episodeNumber?.let { append("第 $it 集 · ") }
                                append(episode.name)
                            }
                            Text(
                                title,
                                color = TextMain,
                                fontSize = 16.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sub = listOfNotNull(
                                formatRuntime(episode.runtimeTicks),
                                episode.rating?.let { "★ %.1f".format(it) }
                            ).joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(sub, color = TextSub, fontSize = 13.sp)
                            }
                            if (!episode.overview.isNullOrBlank()) {
                                Text(
                                    episode.overview,
                                    color = TextSub,
                                    fontSize = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(28.dp)) }
        }
    }
}
