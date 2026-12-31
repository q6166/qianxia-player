package cn.qianxia.player

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class MediaItem(
    val id: String,
    val name: String,
    val type: String,
    val year: Int? = null,
    val overview: String? = null,
    val rating: Double? = null,
    val runtimeTicks: Long? = null,
    val resumeTicks: Long = 0L,
    val playedPercent: Double? = null,
    val seriesName: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val childCount: Int? = null,
    val collectionType: String? = null
)

data class SubtitleStream(
    val url: String,
    val language: String?,
    val title: String?
)

data class PlaybackInfo(
    val mediaSourceId: String?,
    val subtitles: List<SubtitleStream>
)

data class Channel(
    val name: String,
    val group: String,
    val logo: String?,
    val url: String
)

class SessionStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("emby_session", Context.MODE_PRIVATE)

    var server: String
        get() = prefs.getString("server", DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString("server", value).apply()

    var username: String
        get() = prefs.getString("username", "") ?: ""
        set(value) = prefs.edit().putString("username", value).apply()

    var token: String?
        get() = prefs.getString("token", null)
        set(value) = prefs.edit().putString("token", value).apply()

    var userId: String?
        get() = prefs.getString("userId", null)
        set(value) = prefs.edit().putString("userId", value).apply()

    val deviceId: String
        get() {
            var id = prefs.getString("deviceId", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                prefs.edit().putString("deviceId", id).apply()
            }
            return id
        }

    fun clearLogin() {
        prefs.edit().remove("token").remove("userId").apply()
    }

    companion object {
        const val DEFAULT_SERVER = "http://192.168.1.10:8096"
    }
}

class EmbyApi(private val store: SessionStore) {
    // 全 App 共享一个 OkHttpClient：复用连接池，避免每次新建客户端重新握手
    private val client: OkHttpClient get() = sharedClient

    companion object {
        private val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .connectionPool(
                okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES)
            )
            .build()
    }

    val server: String get() = store.server.trimEnd('/')
    val token: String? get() = store.token
    val userId: String? get() = store.userId

    private fun authHeader(): String =
        "MediaBrowser Client=\"QianxiaPlayer\", Device=\"Android\", " +
            "DeviceId=\"${store.deviceId}\", Version=\"0.2\""

    private fun requestBuilder(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("X-Emby-Authorization", authHeader())
            .header("Accept", "application/json")
        store.token?.let { builder.header("X-Emby-Token", it) }
        return builder
    }

    private suspend fun getJson(url: String): JSONObject = withContext(Dispatchers.IO) {
        client.newCall(requestBuilder(url).get().build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw EmbyException(friendlyError(response.code, body))
            }
            if (body.isBlank()) JSONObject() else JSONObject(body)
        }
    }

    private suspend fun postJson(url: String, json: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            val requestBody = json.toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            client.newCall(requestBuilder(url).post(requestBody).build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw EmbyException(friendlyError(response.code, body))
                }
                if (body.isBlank()) JSONObject() else JSONObject(body)
            }
        }

    private fun friendlyError(code: Int, body: String): String = when (code) {
        401, 403 -> "登录失败：用户名或密码不对，或者该账号没有访问权限。"
        404 -> "服务器地址不对，或者 Emby 服务没有在运行（404）。"
        in 500..599 -> "Emby 服务器返回错误（$code），请稍后再试。"
        else -> "请求失败（HTTP $code）${if (body.isNotBlank()) "：${body.take(120)}" else ""}"
    }

    suspend fun login(serverUrl: String, username: String, password: String) {
        val base = normalizeServer(serverUrl)
        store.server = base
        store.username = username
        val payload = JSONObject()
            .put("Username", username)
            .put("Pw", password)
        val result = try {
            postJson("$base/Users/AuthenticateByName", payload)
        } catch (e: EmbyException) {
            throw e
        } catch (e: Exception) {
            throw EmbyException(connectionError(e))
        }
        val accessToken = result.optString("AccessToken")
        val user = result.optJSONObject("User")
        val uid = user?.optString("Id").orEmpty()
        if (accessToken.isBlank() || uid.isBlank()) {
            throw EmbyException("登录响应异常，没有拿到访问令牌。")
        }
        store.token = accessToken
        store.userId = uid
    }

    fun normalizeServer(input: String): String {
        var value = input.trim().trimEnd('/')
        if (value.isBlank()) value = SessionStore.DEFAULT_SERVER
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            value = "http://$value"
        }
        return value
    }

    private fun connectionError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Failed to connect", true) || msg.contains("Connection refused", true) ->
                "连不上服务器：请确认手机和 Emby 在同一网络（或 ZeroTier 已连接），地址和端口正确。"
            msg.contains("timeout", true) || msg.contains("timed out", true) ->
                "连接超时：服务器没有响应，请检查网络和地址。"
            msg.contains("Unable to resolve host", true) ->
                "域名解析失败：请检查服务器地址是否写对。"
            else -> "网络错误：${msg.ifBlank { e.javaClass.simpleName }}"
        }
    }

    private fun requireUser(): String =
        store.userId ?: throw EmbyException("还没有登录，请先在设置页登录 Emby。")

    suspend fun views(): List<MediaItem> {
        val uid = requireUser()
        val json = safeGet("$server/Users/$uid/Views")
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun resume(limit: Int = 20): List<MediaItem> {
        val uid = requireUser()
        val json = safeGet(
            "$server/Users/$uid/Items/Resume?Limit=$limit&Recursive=true" +
                "&MediaTypes=Video&Fields=UserData&EnableImageTypes=Primary,Backdrop&ImageTypeLimit=1"
        )
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun latest(limit: Int = 30): List<MediaItem> {
        val uid = requireUser()
        val url = "$server/Users/$uid/Items/Latest?Limit=$limit" +
            "&IncludeItemTypes=Movie,Series&Fields=UserData&EnableImageTypes=Primary,Backdrop&ImageTypeLimit=1"
        val body = try {
            withContext(Dispatchers.IO) {
                client.newCall(requestBuilder(url).get().build()).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw EmbyException(friendlyError(response.code, text))
                    }
                    text
                }
            }
        } catch (e: EmbyException) {
            throw e
        } catch (e: Exception) {
            throw EmbyException(connectionError(e))
        }
        val trimmed = body.trim()
        return when {
            trimmed.startsWith("[") -> parseItems(JSONArray(trimmed))
            trimmed.startsWith("{") -> parseItems(JSONObject(trimmed).optJSONArray("Items"))
            else -> emptyList()
        }
    }

    suspend fun latestFallback(limit: Int = 30): List<MediaItem> {
        val uid = requireUser()
        val json = safeGet(
            "$server/Users/$uid/Items?Recursive=true&IncludeItemTypes=Movie,Series" +
                "&SortBy=DateCreated&SortOrder=Descending&Limit=$limit&Fields=UserData&EnableImageTypes=Primary,Backdrop&ImageTypeLimit=1"
        )
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun libraryItems(parentId: String, startIndex: Int, limit: Int = 100): List<MediaItem> {
        val uid = requireUser()
        val json = safeGet(
            "$server/Users/$uid/Items?ParentId=$parentId&Recursive=true" +
                "&IncludeItemTypes=Movie,Series&SortBy=SortName&SortOrder=Ascending" +
                "&StartIndex=$startIndex&Limit=$limit&Fields=UserData&EnableImageTypes=Primary&ImageTypeLimit=1"
        )
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun itemDetail(itemId: String): MediaItem {
        val uid = requireUser()
        val json = safeGet("$server/Users/$uid/Items/$itemId")
        return parseItem(json)
    }

    suspend fun seasons(seriesId: String): List<MediaItem> {
        val uid = requireUser()
        val json = safeGet("$server/Shows/$seriesId/Seasons?UserId=$uid")
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun episodes(seriesId: String, seasonId: String): List<MediaItem> {
        val uid = requireUser()
        val json = safeGet(
            "$server/Shows/$seriesId/Episodes?UserId=$uid&SeasonId=$seasonId&Fields=Overview,UserData&EnableImageTypes=Primary&ImageTypeLimit=1"
        )
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun search(term: String, limit: Int = 60): List<MediaItem> {
        val uid = requireUser()
        val encoded = URLEncoder.encode(term, "UTF-8")
        val json = safeGet(
            "$server/Users/$uid/Items?SearchTerm=$encoded&Recursive=true" +
                "&IncludeItemTypes=Movie,Series,Episode&Limit=$limit&Fields=UserData&EnableImageTypes=Primary&ImageTypeLimit=1"
        )
        return parseItems(json.optJSONArray("Items"))
    }

    suspend fun playbackInfo(itemId: String): PlaybackInfo {
        val uid = try { requireUser() } catch (e: Exception) {
            return PlaybackInfo(null, emptyList())
        }
        val payload = JSONObject()
            .put("UserId", uid)
            .put("MaxStreamingBitrate", 120_000_000)
            .put("EnableDirectPlay", true)
            .put("EnableDirectStream", true)
            .put("EnableTranscoding", true)
        val json = try {
            postJson("$server/Items/$itemId/PlaybackInfo", payload)
        } catch (e: Exception) {
            return PlaybackInfo(null, emptyList())
        }
        val sources = json.optJSONArray("MediaSources") ?: return PlaybackInfo(null, emptyList())
        if (sources.length() == 0) return PlaybackInfo(null, emptyList())
        val source = sources.optJSONObject(0) ?: return PlaybackInfo(null, emptyList())
        val mediaSourceId = source.optString("Id").ifBlank { null }
        val subtitles = mutableListOf<SubtitleStream>()
        val streams = source.optJSONArray("MediaStreams")
        if (streams != null) {
            for (i in 0 until streams.length()) {
                val stream = streams.optJSONObject(i) ?: continue
                if (stream.optString("Type") == "Subtitle" &&
                    stream.optString("DeliveryMethod") == "External"
                ) {
                    val deliveryUrl = stream.optString("DeliveryUrl")
                    if (deliveryUrl.isNotBlank()) {
                        val fullUrl = if (deliveryUrl.startsWith("http")) {
                            deliveryUrl
                        } else {
                            server + if (deliveryUrl.startsWith("/")) deliveryUrl else "/$deliveryUrl"
                        }
                        subtitles.add(
                            SubtitleStream(
                                url = fullUrl,
                                language = stream.optString("Language").ifBlank { null },
                                title = stream.optString("DisplayTitle")
                                    .ifBlank { stream.optString("Title") }
                                    .ifBlank { null }
                            )
                        )
                    }
                }
            }
        }
        return PlaybackInfo(mediaSourceId, subtitles)
    }

    fun streamUrl(itemId: String, mediaSourceId: String?): String {
        val tokenPart = store.token?.let { "&api_key=$it" }.orEmpty()
        val sourcePart = mediaSourceId?.let { "&MediaSourceId=$it" }.orEmpty()
        return "$server/Videos/$itemId/stream?Static=true$sourcePart$tokenPart"
    }

    fun imageUrl(itemId: String, type: String, maxWidth: Int = 360): String {
        val tokenPart = store.token?.let { "&api_key=$it" }.orEmpty()
        return "$server/Items/$itemId/Images/$type?MaxWidth=$maxWidth&Quality=75$tokenPart"
    }

    suspend fun reportPlaying(itemId: String, positionTicks: Long) {
        report("/Sessions/Playing", itemId, positionTicks, isPaused = false)
    }

    suspend fun reportProgress(itemId: String, positionTicks: Long, isPaused: Boolean) {
        report("/Sessions/Playing/Progress", itemId, positionTicks, isPaused)
    }

    suspend fun reportStopped(itemId: String, positionTicks: Long) {
        report("/Sessions/Playing/Stopped", itemId, positionTicks, isPaused = false)
    }

    private suspend fun report(path: String, itemId: String, positionTicks: Long, isPaused: Boolean) {
        try {
            val payload = JSONObject()
                .put("ItemId", itemId)
                .put("PositionTicks", positionTicks)
                .put("IsPaused", isPaused)
                .put("PlayMethod", "DirectStream")
            postJson(server + path, payload)
        } catch (e: Exception) {
            // 进度上报失败不阻塞播放
        }
    }

    private suspend fun safeGet(url: String): JSONObject {
        return try {
            getJson(url)
        } catch (e: EmbyException) {
            throw e
        } catch (e: Exception) {
            throw EmbyException(connectionError(e))
        }
    }

    private fun parseItems(array: JSONArray?): List<MediaItem> {
        if (array == null) return emptyList()
        val result = mutableListOf<MediaItem>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            result.add(parseItem(obj))
        }
        return result
    }

    private fun parseItem(obj: JSONObject): MediaItem {
        val userData = obj.optJSONObject("UserData")
        return MediaItem(
            id = obj.optString("Id"),
            name = obj.optString("Name").ifBlank { "未命名" },
            type = obj.optString("Type"),
            year = if (obj.has("ProductionYear") && !obj.isNull("ProductionYear")) {
                obj.optInt("ProductionYear")
            } else null,
            overview = obj.optString("Overview").ifBlank { null },
            rating = if (obj.has("CommunityRating") && !obj.isNull("CommunityRating")) {
                obj.optDouble("CommunityRating")
            } else null,
            runtimeTicks = if (obj.has("RunTimeTicks") && !obj.isNull("RunTimeTicks")) {
                obj.optLong("RunTimeTicks")
            } else null,
            resumeTicks = userData?.optLong("PlaybackPositionTicks") ?: 0L,
            playedPercent = if (userData != null && userData.has("PlayedPercentage") &&
                !userData.isNull("PlayedPercentage")
            ) {
                userData.optDouble("PlayedPercentage")
            } else null,
            seriesName = obj.optString("SeriesName").ifBlank { null },
            seasonNumber = if (obj.has("ParentIndexNumber") && !obj.isNull("ParentIndexNumber")) {
                obj.optInt("ParentIndexNumber")
            } else null,
            episodeNumber = if (obj.has("IndexNumber") && !obj.isNull("IndexNumber")) {
                obj.optInt("IndexNumber")
            } else null,
            childCount = if (obj.has("ChildCount") && !obj.isNull("ChildCount")) {
                obj.optInt("ChildCount")
            } else null,
            collectionType = obj.optString("CollectionType").ifBlank { null }
        )
    }
}

class EmbyException(message: String) : Exception(message)

fun parseM3u(content: String): List<Channel> {
    val channels = mutableListOf<Channel>()
    var name = ""
    var group = "其他"
    var logo: String? = null
    val logoRegex = Regex("""tvg-logo="([^"]*)"""")
    val groupRegex = Regex("""group-title="([^"]*)"""")
    for (rawLine in content.lines()) {
        val line = rawLine.trim()
        when {
            line.startsWith("#EXTINF") -> {
                name = line.substringAfterLast(",").trim()
                group = groupRegex.find(line)?.groupValues?.get(1)?.ifBlank { "其他" } ?: "其他"
                logo = logoRegex.find(line)?.groupValues?.get(1)?.ifBlank { null }
            }
            line.isNotBlank() && !line.startsWith("#") -> {
                if (name.isNotBlank()) {
                    channels.add(Channel(name, group, logo, line))
                }
                name = ""
                logo = null
            }
        }
    }
    return channels
}

fun formatRuntime(ticks: Long?): String? {
    if (ticks == null || ticks <= 0) return null
    val totalMinutes = ticks / 10_000_000 / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours}小时${minutes}分" else "${minutes}分钟"
}
