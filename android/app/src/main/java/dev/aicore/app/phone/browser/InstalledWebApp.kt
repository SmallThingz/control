package dev.aicore.app.phone.browser

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.PersistableBundle
import android.util.Base64
import android.webkit.WebView
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneActivity
import java.net.URI
import java.util.UUID
import app.smallthingz.injector.ShortcutPinDispatch
import app.smallthingz.injector.shortcutPinDispatch
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import org.json.JSONObject

/** A launcher document uses the normal browser profile, separate from the user's open tabs. */
class InstalledWebAppActivity : PhoneActivity() {
    @WorkerThread
    internal fun pinnedApp(id: String): WebAppTarget? {
        if (!id.startsWith("webapp-")) return null
        val shortcut = getSystemService(ShortcutManager::class.java)?.pinnedShortcuts
            ?.firstOrNull { it.id == id && it.isEnabled } ?: return null
        val data = shortcut.extras ?: return null
        val start = BrowserAddress.restorableUrl(data.getString("start")) ?: return null
        return WebAppTarget.resolve(start, start, data.getString("scope"))
    }
}

internal data class WebAppTarget(val start: String, val scope: String) {
    fun contains(url: String?): Boolean {
        val uri = url?.let(BrowserAddress::navigationUri) ?: return false
        val path = uri.normalize().rawPath.ifEmpty { "/" }
        return BrowserAddress.httpsOrigin(url) == BrowserAddress.httpsOrigin(start) &&
            path.startsWith(URI(scope).rawPath)
    }

    companion object {
        fun resolve(page: String, start: String?, scope: String?): WebAppTarget {
            val origin = requireNotNull(BrowserAddress.httpsOrigin(page))
            fun sameSite(url: String?) = BrowserAddress.restorableUrl(url)?.takeIf {
                it.toByteArray().size <= 4096 && BrowserAddress.httpsOrigin(it) == origin
            }
            val launch = sameSite(start) ?: page
            val defaultPath = URI(launch).normalize().rawPath.substringBeforeLast('/', "") + "/"
            val declared = sameSite(scope)?.let { URI(it).normalize().rawPath.ifEmpty { "/" } }
            val path = if (declared != null && URI(launch).normalize().rawPath.ifEmpty { "/" }.startsWith(declared))
                declared else defaultPath
            return WebAppTarget(launch, origin + path)
        }
    }
}

private fun manifestIcon(encoded: String): Bitmap? = runCatching {
    if (encoded.length !in 1..262144) return null
    val bytes = Base64.decode(encoded, Base64.DEFAULT)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth != 192 || bounds.outHeight != 192) return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

@MainThread
internal fun requestWebApp(web: WebView, page: String, current: () -> Boolean, failed: () -> Unit) {
    val context = web.context
    val manager = context.getSystemService(ShortcutManager::class.java)
    if (manager == null || !manager.isRequestPinShortcutSupported || page.toByteArray().size > 4096) {
        failed()
        return
    }
    val dispatch = shortcutPinDispatch()
    fun pin(metadata: JSONObject) {
        if (!current()) return
        // WebView values are captured on its owner thread; no worker retains or accesses WebView.
        val start = metadata.optString("start")
        val scope = metadata.optString("scope")
        val (label, fallbackIcon) = runCatching {
            val label = metadata.optString("name").browserTitle().ifBlank {
                web.title.orEmpty().browserTitle().ifBlank { URI(page).host }
            }
            val icon = web.favicon?.let(Icon::createWithBitmap)
                ?: Icon.createWithResource(context, R.mipmap.ic_launcher)
            label to icon
        }.getOrElse {
            failed()
            return
        }
        val encodedIcon = metadata.optString("icon").takeIf { it.length <= 262144 }.orEmpty()
        val appContext = context.applicationContext
        dispatch.enqueue(current, failed, prepare = ShortcutPinDispatch.Prepare {
            val app = WebAppTarget.resolve(page, start, scope)
            val id = "webapp-" + UUID.nameUUIDFromBytes(app.start.toByteArray())
            val target = Intent(appContext, InstalledWebAppActivity::class.java)
                .setAction(Intent.ACTION_VIEW).setData(Uri.parse("control-webapp://launch/$id"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            val extras = PersistableBundle().apply {
                putString("start", app.start)
                putString("scope", app.scope)
            }
            val icon = manifestIcon(encodedIcon)?.let(Icon::createWithBitmap) ?: fallbackIcon
            ShortcutInfo.Builder(appContext, id).setShortLabel(label)
                .setLongLabel(URI(app.start).host).setIcon(icon).setIntent(target).setExtras(extras).build()
        }, request = ShortcutPinDispatch.Request { shortcut -> manager.requestPinShortcut(shortcut, null) })
    }
    if (!web.settings.javaScriptEnabled) return pin(JSONObject())
    val script = context.assets.open("web-app.js").bufferedReader().use { it.readText() }
    val key = "__control_" + UUID.randomUUID().toString().replace("-", "")
    // A bounded poll keeps untrusted page content out of native JavascriptInterface bridges.
    fun poll(left: Int) {
        if (!current()) return
        web.evaluateJavascript("(() => {const v=window.$key;if(!v?.done && $left>0)return null;delete window.$key;return v;})()") { raw ->
            if (!current()) return@evaluateJavascript
            if (left > 0 && raw == "null") web.postDelayed({ poll(left - 1) }, 100)
            else pin(runCatching { JSONObject(raw) }.getOrDefault(JSONObject()))
        }
    }
    web.evaluateJavascript("$script('$key')") { poll(30) }
}
