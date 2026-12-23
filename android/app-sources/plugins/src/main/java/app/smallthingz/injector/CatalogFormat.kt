package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest

data class CatalogSource(val url: String, val documentUrl: String, val sha256: String, val builtin: Boolean = false)

internal fun decodeCatalogSources(default: CatalogSource, raw: String): List<CatalogSource> {
    val saved = JSONArray(raw)
    require(saved.length() <= 32) { "Too many catalogs." }
    val custom = List(saved.length()) { i ->
        val item = saved.getJSONObject(i)
        CatalogSource(catalogHttps(URI(item.getString("url"))).toString(),
            catalogHttps(URI(item.getString("documentUrl"))).toString(), catalogHash(item.getString("sha256")))
    }
    return listOf(default) + custom.filter { it.url != default.url }.distinctBy { it.url }
}

internal fun removeCatalogSource(default: CatalogSource, sources: List<CatalogSource>, url: String): List<CatalogSource> {
    require(url != default.url) { "The default catalog cannot be removed." }
    return listOf(default) + sources.filter { it.url != default.url && it.url != url }
}

data class CatalogIcon(val builtin: String = "plugin", val path: String? = null, val sha256: String? = null)

data class CatalogEntry(val name: String, val description: String, val release: GithubReleasePin, val icon: CatalogIcon) {
    val key: String get() = "${release.repository}@${release.commit}:${release.asset}"
}

data class CatalogDocument(val name: String, val description: String, val entries: List<CatalogEntry>) {
    companion object {
        fun parse(raw: String): CatalogDocument {
            require(raw.length <= 1024 * 1024) { "Catalog is too large" }
            val json = JSONObject(raw)
            val entries = json.getJSONArray("plugins")
            require(entries.length() <= 512) { "Catalog has too many plugins" }
            val result = List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                val icon = when (val value = entry.opt("icon")) {
                    null, JSONObject.NULL -> CatalogIcon()
                    is String -> {
                        require(PluginPresentationIcon.entries.any { it.name.lowercase() == value }) { "Unknown built-in icon" }
                        CatalogIcon(builtin = value)
                    }
                    is JSONObject -> CatalogIcon(path = PluginManifest.path(value.getString("path")),
                        sha256 = catalogHash(value.getString("sha256")))
                    else -> error("Expected an icon name or pinned image")
                }
                CatalogEntry(catalogText(entry, "name", 200), catalogText(entry, "description", 2000),
                    GithubReleasePin.parse(entry.getJSONObject("release")), icon)
            }
            require(result.map { it.key }.distinct().size == result.size) { "Duplicate catalog release" }
            return CatalogDocument(catalogText(json, "name", 200), catalogText(json, "description", 2000), result)
        }
    }
}

internal fun catalogHash(value: String): String {
    require(value.matches(Regex("[a-fA-F0-9]{64}"))) { "Expected a SHA-256 hash" }
    return value.lowercase()
}

internal fun catalogDigest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

internal fun verifyCatalogBytes(bytes: ByteArray, expected: String) {
    require(catalogDigest(bytes) == catalogHash(expected)) {
        "Catalog changed. Remove and add it again to review the new catalog."
    }
}

internal fun catalogHttps(uri: URI): URI = uri.also {
    require(it.scheme.equals("https", true) && !it.host.isNullOrEmpty() && it.userInfo == null && it.fragment == null) {
        "Enter an HTTPS catalog file or GitHub repository URL."
    }
}

private fun catalogText(json: JSONObject, key: String, limit: Int): String = json.getString(key).also {
    require(it.isNotBlank() && it.length <= limit && it.none { c -> c.isISOControl() }) { "Invalid catalog $key" }
}
