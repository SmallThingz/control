package dev.aicore.app.phone

import android.content.Context
import androidx.annotation.Keep
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform

internal object PhoneAppTools {
    @Volatile private var app: Context? = null
    private val pythonLock = Any()
    private val actorKey = Regex("[0-9a-f]{64}")
    private const val unavailable = "{\"error\":\"Messaging is unavailable.\"}"

    fun initialize(context: Context) {
        app = context.applicationContext
    }

    fun filesDir(): String? = runCatching { app?.filesDir?.canonicalPath }.getOrNull()

    @Keep
    @JvmStatic
    fun dispatchTopics(actor: String, arguments: String): String {
        val context = app ?: return unavailable
        if (!actorKey.matches(actor)) return unavailable
        return try {
            val database = context.filesDir.canonicalFile.resolve("topics.sqlite3")
            val python = synchronized(pythonLock) {
                if (!Python.isStarted()) Python.start(AndroidPlatform(context))
                Python.getInstance()
            }
            python.getModule("control_topics_adapter")
                .callAttr("dispatch", database.path, actor, arguments).toString()
        } catch (_: Exception) {
            unavailable
        } catch (_: LinkageError) {
            unavailable
        }
    }
}
