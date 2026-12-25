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
import org.json.JSONObject

/** A launcher document uses the normal browser profile, separate from the user's open tabs. */
class InstalledWebAppActivity : PhoneActivity() {
    internal fun pinnedApp(): WebAppTarget? {
        val id = intent.data?.lastPathSegment ?: return null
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

internal fun requestWebApp(web: WebView, page: String, current: () -> Boolean, failed: () -> Unit) {
    val context = web.context
    val manager = context.getSystemService(ShortcutManager::class.java)
    if (manager == null || !manager.isRequestPinShortcutSupported || page.toByteArray().size > 4096) {
        failed()
        return
    }
    fun pin(metadata: JSONObject) {
        if (!current()) return
        val requested = runCatching {
            val app = WebAppTarget.resolve(page, metadata.optString("start"), metadata.optString("scope"))
            val label = metadata.optString("name").browserTitle().ifBlank {
                web.title.orEmpty().browserTitle().ifBlank { URI(page).host }
            }
            val id = "webapp-" + UUID.nameUUIDFromBytes(app.start.toByteArray())
            val target = Intent(context, InstalledWebAppActivity::class.java)
                .setAction(Intent.ACTION_VIEW).setData(Uri.parse("control-webapp://launch/$id"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            val extras = PersistableBundle().apply {
                putString("start", app.start)
                putString("scope", app.scope)
            }
            val icon = (manifestIcon(metadata.optString("icon")) ?: web.favicon)?.let(Icon::createWithBitmap)
                ?: Icon.createWithResource(context, R.mipmap.ic_launcher)
            val shortcut = ShortcutInfo.Builder(context, id).setShortLabel(label)
                .setLongLabel(URI(app.start).host).setIcon(icon).setIntent(target).setExtras(extras).build()
            manager.requestPinShortcut(shortcut, null)
        }.getOrDefault(false)
        if (!requested) failed()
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
