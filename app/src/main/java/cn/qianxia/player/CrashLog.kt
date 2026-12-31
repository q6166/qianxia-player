package cn.qianxia.player

import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 把最近一次崩溃/播放异常存到本地，设置页可查看，方便真机排查。 */
object CrashLog {
    private const val PREFS = "crash_log"
    private const val KEY = "last_crash"

    fun record(context: Context, where: String, error: Throwable) {
        runCatching {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
            val text = "[$time] $where\n${sw.toString().take(4000)}"
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, text).apply()
        }
    }

    fun last(context: Context): String? =
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        }.getOrNull()

    fun clear(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY).apply()
        }
    }

    /** 全局兜底：记录未捕获异常后交还系统默认处理，避免静默闪退无迹可查。 */
    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(appContext, "uncaught(${thread.name})", error)
            previous?.uncaughtException(thread, error)
        }
    }
}
