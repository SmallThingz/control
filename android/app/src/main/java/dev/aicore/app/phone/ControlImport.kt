package dev.aicore.app.phone

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import dev.aicore.app.phone.mcp.AndroidMcpClient
import android.util.JsonReader
import android.util.JsonToken
import dev.aicore.app.phone.browser.BrowserAppStore
import dev.aicore.app.phone.browser.browserSitePermissionPrefix
import dev.aicore.app.phone.browser.BrowserBackend
import dev.aicore.app.phone.browser.BrowserContentSettings
import dev.aicore.app.phone.browser.BrowserAddress
import dev.aicore.app.phone.browser.BrowserProtectedMedia
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipFile

internal sealed class ControlImport {
    class Settings(val data: JSONObject) : ControlImport()
    class AppData(val directory: File) : ControlImport()
    class Unified(val directory: File) : ControlImport()
    class Browser(val directory: File) : ControlImport()

    fun directoryOrNull(): File? = when (this) {
        is Settings -> null
        is AppData -> directory
        is Unified -> directory
        is Browser -> directory
    }
}

internal fun readControlImport(context: Context, source: InputStream, checkCancelled: () -> Unit): ControlImport {
    val input = source.buffered()
    input.mark(4)
    val zip = input.read() == 'P'.code && input.read() == 'K'.code
    input.reset()
    if (!zip) {
        val json = readControlJson(input, 64 * 1024)
        validateControlSettings(json)
        return ControlImport.Settings(json)
    }
    val cache = File(context.cacheDir.canonicalFile, "control-import")
    check(cache.isDirectory || cache.mkdir())
    val directory = Files.createTempDirectory(cache.toPath(), "backup-").toFile()
    try {
        val archive = File(directory, "input.zip")
        archive.outputStream().buffered().use { copyControlBytes(input, it, maxProfileBytes + 80L * 1024 * 1024, checkCancelled) }
        checkControlZipDirectory(archive)
        val (appData, browser) = ZipFile(archive).use { zip ->
            var remaining = maxProfileBytes
            for (entry in zip.entries()) {
                checkCancelled()
                require(entry.size in 0..remaining)
                remaining -= entry.size
            }
            (zip.getEntry(toolDataSettingsEntry) != null) to (zip.getEntry("browser-settings.json") != null)
        }
        val unified = appData && browser
        if (appData) {
            val payload = File(directory, toolDataPayload)
            check(payload.mkdir())
            unpackControlToolDataArchive(archive, payload, unified, checkCancelled)
            val settings = File(payload, toolDataSettingsEntry)
            settings.inputStream().use {
                val value = readControlJson(it, 64 * 1024)
                validateControlSettings(value)
                PersonalAppsRepository(context).validateBackup(value, payload)
            }
            File(payload, "memory.json").takeIf(File::exists)?.let { memory ->
                val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                JsonReader(InputStreamReader(memory.inputStream(), decoder)).use { reader ->
                    require(reader.peek() == JsonToken.BEGIN_OBJECT)
                    reader.skipValue()
                    require(reader.peek() == JsonToken.END_DOCUMENT)
                }
            }
            checkCancelled()
            File(payload, topicsDatabase).takeIf(File::exists)?.let(PhoneAppTools::validateTopics)
            File(payload, ".control-skills-initialized").takeIf(File::exists)?.let { require(it.length() == 0L) }
            checkCancelled()
            Files.move(settings.toPath(), File(directory, "settings.json").toPath())
            syncTransferDirectory(payload)
            syncTransferDirectory(directory)
            if (!unified) {
                check(archive.delete())
                return ControlImport.AppData(directory)
            }
        }
        unpackControlBrowserArchive(archive, directory, unified, checkCancelled)
        check(archive.delete())
        val profile = File(directory, "app_webview")
        val settings = browserManifest(directory)
        validateBrowserSettings(settings)
        require(settings.getBoolean("webViewProfilePresent") || !profile.exists())
        check(profile.isDirectory || profile.mkdir())
        Files.walk(profile.toPath()).use { paths ->
            paths.filter { Files.isDirectory(it) }.sorted(Comparator.reverseOrder()).forEach { syncTransferDirectory(it.toFile()) }
        }
        syncTransferDirectory(directory)
        return if (unified) ControlImport.Unified(directory) else ControlImport.Browser(directory)
    } catch (failure: Exception) {
        removeControlTree(directory)
        throw failure
    }
}

private fun readControlJson(input: InputStream, limit: Int): JSONObject {
    val bytes = readControlBytes(input, limit)
    try {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        return JsonReader(InputStreamReader(bytes.inputStream(), decoder)).use { reader ->
            reader.isLenient = false
            val value = readJsonValue(reader, 0) as JSONObject
            require(reader.peek() == JsonToken.END_DOCUMENT)
            value
        }
    } finally {
        bytes.fill(0)
    }
}

private fun readJsonValue(reader: JsonReader, depth: Int): Any {
    require(depth <= 8)
    return when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { result ->
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(!result.has(key) && result.length() < 32)
                result.put(key, readJsonValue(reader, depth + 1))
            }
            reader.endObject()
        }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { result ->
            reader.beginArray()
            while (reader.hasNext()) {
                require(result.length() < maxBrowserExportOrigins)
                result.put(readJsonValue(reader, depth + 1))
            }
            reader.endArray()
        }
        JsonToken.STRING -> reader.nextString()
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NUMBER -> reader.nextString().toInt()
        JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
        else -> throw IllegalArgumentException("Invalid JSON")
    }
}

private fun JSONObject.string(key: String) = get(key) as String
private fun JSONObject.optionalString(key: String) = if (has(key)) string(key) else null
private fun JSONObject.flag(key: String) = get(key) as Boolean
private fun JSONObject.strings(key: String): List<String> {
    val values = getJSONArray(key)
    return (0 until values.length()).map { values.get(it) as String }
}

internal fun validateControlSettings(value: JSONObject) {
    require(value.get("schemaVersion") == 1 && value.string("format") == "control-settings")
    require(value.string("theme") in setOf("SYSTEM", "LIGHT", "DARK"))
    val provider = TunnelProvider.valueOf(value.string("tunnelProvider"))
    value.optionalString("cloudflareMode")?.let(CloudflareConnectionMode::valueOf)
    val endpoint = value.optJSONObjectOrMissing("localEndpoint")?.toLocalMcpEndpoint()
    if (provider == TunnelProvider.LOCAL) endpoint?.forListener()
    if (value.has("localAppsEnabled")) value.flag("localAppsEnabled")
    val rootVerified = value.flag("rootSelected")
    if (value.has("rootRequested")) {
        val rootRequested = value.flag("rootRequested")
        require(!rootVerified || rootRequested)
    }
    value.optionalString("browserBackend")?.let { require(it == BrowserBackend.BUILT_IN || BrowserBackend.isPackageName(it)) }
    if (value.has(PhoneHistoryLimit.SETTINGS_KEY)) value.historyLimit()
    if (value.has("disableBuiltInBrowser")) value.flag("disableBuiltInBrowser")
    value.optJSONObjectOrMissing(BROWSER_CONTENT_SETTINGS_FIELD)?.let(::readBrowserContentBackup)
    if (value.has("agentRequestsEnabled")) value.flag("agentRequestsEnabled")
    if (value.has("agentRequestOverlaysEnabled")) value.flag("agentRequestOverlaysEnabled")
    if (value.has("selectedTargets")) {
        require(value.strings("selectedTargets").all { it in setOf("android", "termux", "shizuku", "root") })
    }
    if (value.has("selectedShizukuUid")) require(isShizukuBrokerUid(value.get("selectedShizukuUid") as Int))
    value.optJSONObjectOrMissing("controller")?.let(::controller)
    value.optJSONObjectOrMissing("nativeController")?.let { require(controller(it).profile.kind == RememberedControllerKind.ON_DEVICE_MCP) }
    value.optionalString("preparedControllerBearer")?.let { require(Regex("[0-9a-f]{64}").matches(it)) }
    value.optJSONObjectOrMissing("chatgpt")?.let(::chatGpt)
    value.optionalString("cloudflareToken")?.let { require(Regex("[A-Za-z0-9+/_-]{16,8190}={0,2}").matches(it)) }
    value.optJSONObjectOrMissing("cloudflareOAuth")?.let(::cloudflareOAuthConfig)
}

private fun cloudflareOAuthConfig(value: JSONObject): CloudflareOAuthConfig =
    requireNotNull(CloudflareOAuthConfig.fromFields(value.string("publicOrigin"), value.string("ownerKey")))

private fun CloudflareOAuthConfig.toSettingsJson() =
    JSONObject().put("publicOrigin", publicOrigin).put("ownerKey", ownerKey)

private const val BROWSER_DISABLE_BUILT_IN = "browser_disable_builtin"
private const val BROWSER_BACKEND_REVISION = "browser_backend_revision"
private const val INITIAL_BROWSER_REVISION = "00000000000000000000000000000000"

internal data class PhoneBrowserPreferences(
    val packageName: String? = BrowserBackend.BUILT_IN,
    val disableBuiltIn: Boolean = true,
) {
    val usesChromium get() = packageName != BrowserBackend.BUILT_IN
}

internal data class PhoneBrowserSelection(val packageName: String, val revision: String, val disableBuiltIn: Boolean = true) {
    val preferences get() = PhoneBrowserPreferences(packageName, disableBuiltIn)
    val builtInAvailable get() = packageName == BrowserBackend.BUILT_IN || !disableBuiltIn

    fun allowsAction(name: String, routesToInstalledBrowser: Boolean): Boolean = when {
        name.startsWith("browser_") -> builtInAvailable
        name.startsWith("cdp_") && !routesToInstalledBrowser -> builtInAvailable
        else -> true
    }
}

private fun JSONObject.historyLimit(): Int {
    val limit = get(PhoneHistoryLimit.SETTINGS_KEY)
    require(limit is Int && limit in PhoneHistoryLimit.MIN..PhoneHistoryLimit.MAX)
    return limit
}

private fun historyPreferences(context: Context) =
    deviceStorage(context).getSharedPreferences("control.tool-history", Context.MODE_PRIVATE)

internal data class PhonePollSettings(val browser: PhoneBrowserSelection?, val historyLimit: Int?)

/** Browser and history admission on a poll see the same commit and inspect the rollback marker once. */
internal fun phonePollSettings(context: Context, browser: Boolean, history: Boolean): PhonePollSettings {
    if (!browser && !history) return PhonePollSettings(null, null)
    val defaultBrowser = if (browser) PhoneBrowserSelection(BrowserBackend.BUILT_IN, INITIAL_BROWSER_REVISION) else null
    val fallback = PhonePollSettings(defaultBrowser, PhoneHistoryLimit.MIN.takeIf { history })
    fun currentHistory() = if (history)
        historyPreferences(context).getInt(PhoneHistoryLimit.SETTINGS_KEY, PhoneHistoryLimit.DEFAULT) else null

    val pending = pendingSettingsImportWhenUnlocked(context)
    if (pending == null) return CommittedPhoneSettings.access {
        // During Direct Boot an interrupted transaction's credential-protected journal is unavailable.
        if (!history || CommittedPhoneSettings.markerPresent(settingsDeviceMarker(context))) fallback
        else PhonePollSettings(defaultBrowser, currentHistory())
    }
    return readCommittedPhonePreferences(pending, fallback, ::readOriginalPhoneSettings, original = { original ->
        val selection = if (browser) PhoneBrowserSelection(
            original.optionalString("browserBackend") ?: BrowserBackend.BUILT_IN,
            original.optionalString("browserBackendRevision") ?: INITIAL_BROWSER_REVISION,
            !original.has("disableBuiltInBrowser") || original.flag("disableBuiltInBrowser")) else null
        val limit = if (!history) null else if (original.has(PhoneHistoryLimit.SETTINGS_KEY))
            original.historyLimit() else PhoneHistoryLimit.DEFAULT
        PhonePollSettings(selection, limit)
    }, current = {
        val selection = if (browser) {
            val preferences = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE)
            PhoneBrowserSelection(BrowserBackend.read(preferences),
                preferences.getString(BROWSER_BACKEND_REVISION, null) ?: INITIAL_BROWSER_REVISION,
                preferences.getBoolean(BROWSER_DISABLE_BUILT_IN, true))
        } else null
        PhonePollSettings(selection, currentHistory())
    })
}

internal fun phoneBrowserSelection(context: Context): PhoneBrowserSelection =
    requireNotNull(phonePollSettings(context, browser = true, history = false).browser)

internal fun phoneHistoryLimit(context: Context): Int =
    requireNotNull(phonePollSettings(context, browser = false, history = true).historyLimit)

internal fun readCommittedAgentRequestPreferences(
    context: Context, readCurrent: () -> AgentRequestPreferences,
): AgentRequestPreferences = readCommittedPhonePreferences(context, AgentRequestPreferences(), original = {
    AgentRequestPreferences(
        enabled = it.has("agentRequestsEnabled") && it.flag("agentRequestsEnabled"),
        overlayEnabled = if (it.has("agentRequestOverlaysEnabled")) it.flag("agentRequestOverlaysEnabled")
            else DEFAULT_AGENT_REQUEST_OVERLAY,
    )
}, current = readCurrent)

internal fun readCommittedBrowserContentPreferences(
    context: Context, preferences: SharedPreferences,
): BrowserContentSettings {
    val pending = pendingSettingsImportWhenUnlocked(context) ?: return BrowserContentSettings()
    return readCommittedBrowserContentPreferences(pending, current = { readBrowserContentPreferences(preferences) })
}

internal fun readCommittedBrowserContentPreferences(
    pending: File, current: () -> BrowserContentSettings,
    readOriginal: (File) -> JSONObject = ::readOriginalPhoneSettings,
): BrowserContentSettings = readCommittedPhonePreferences(
    pending, BrowserContentSettings(), readOriginal,
    original = { it.optJSONObjectOrMissing(BROWSER_CONTENT_SETTINGS_FIELD)?.let(::readBrowserContentBackup) ?: current() },
    current = current,
)

private fun <T> readCommittedPhonePreferences(
    context: Context, fallback: T, original: (JSONObject) -> T, current: () -> T,
): T {
    val pending = pendingSettingsImportWhenUnlocked(context) ?: return fallback
    return readCommittedPhonePreferences(pending, fallback, ::readOriginalPhoneSettings, original, current)
}

private fun <T> readCommittedPhonePreferences(
    pending: File, fallback: T, readOriginal: (File) -> JSONObject, original: (JSONObject) -> T, current: () -> T,
): T = CommittedPhoneSettings.read(pending,
    original = { runCatching { original(readOriginal(it)) }.getOrDefault(fallback) },
    current = current,
)

private fun readOriginalPhoneSettings(file: File): JSONObject =
    file.inputStream().use { readControlJson(it, 64 * 1024) }

private fun JSONObject.putAgentRequestPreferences(value: AgentRequestPreferences?): JSONObject =
    put("agentRequestsEnabled", value?.enabled).put("agentRequestOverlaysEnabled", value?.overlayEnabled)

private fun JSONObject.optJSONObjectOrMissing(key: String) = if (has(key)) getJSONObject(key) else null

private fun controller(value: JSONObject): RememberedControllerCredentials {
    val profile = RememberedControllerProfile(value.string("id"), value.string("label"),
        RememberedControllerKind.valueOf(value.string("kind")), value.optionalString("origin"))
    val bearer = value.string("bearer")
    require(Regex("[0-9a-f]{64}").matches(bearer))
    return RememberedControllerCredentials(profile, bearer)
}

private fun chatGpt(value: JSONObject) = requireNotNull(ChatGptTunnelConfig.fromFields(
    value.string("tunnelId"), value.string("apiKey"), value.optionalString("organizationId")))

private fun browserManifest(directory: File): JSONObject =
    File(directory, "browser-settings.json").inputStream().use { readControlJson(it, maxBrowserSettingsBytes) }

private fun validateBrowserSettings(value: JSONObject): Map<String, String> {
    value.flag("webViewProfilePresent")
    readBrowserContentBackup(value)
    for (key in listOf("unblockedOrigins", "protectedMediaOrigins")) {
        require(value.strings(key).all(::validBrowserArchiveOrigin))
    }
    val visits = value.getJSONArray("recentVisits")
    require(visits.length() <= 80)
    for (index in 0 until visits.length()) {
        val visit = visits.getJSONObject(index)
        val url = visit.string("url")
        require(BrowserAddress.historyUrl(url) == url && visit.string("title").length <= 120)
    }
    return readBrowserSitePermissions(value, value.strings("protectedMediaOrigins").toSet())
}

internal fun pendingBrowserImport(context: Context) = File(context.noBackupFilesDir, "control-browser-restore")

/** Only called in a fresh process, before the activity permits any browser work. */
internal fun activateControlBrowserImport(context: Context) {
    val pending = pendingBrowserImport(context)
    if (!pending.exists()) return
    val settings = browserManifest(pending)
    val permissions = validateBrowserSettings(settings)
    installControlProfile(pending, File(context.dataDir, "app_webview")) { applyBrowserManifest(context, settings, permissions) }
    retireControlImport(pending, File(context.cacheDir, "control-import"))
}

private fun applyBrowserManifest(context: Context, settings: JSONObject, sitePermissions: Map<String, String>) {
    val preferences = browserContentPreferences(context)
    val edit = preferences.edit().putBrowserContentSettings(readBrowserContentBackup(settings))
        .putStringSet("unblocked_origins", settings.strings("unblockedOrigins").toSet())
        .putStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, settings.strings("protectedMediaOrigins").toSet())
        .putString("recent_visits", settings.getJSONArray("recentVisits").toString())
    for ((key, choice) in browserSitePermissionChanges(preferences.all.keys, sitePermissions)) {
        if (choice == null) edit.remove(key) else edit.putString(key, choice)
    }
    check(edit.commit())
}

internal fun isPendingUnifiedImport(context: Context) =
    File(pendingSettingsImport(context), "browser-settings.json").isFile

// Journal only preferences that browser import can replace. Keep raw history and presence
// so rollback also preserves values that would be normalized by portable export.
private fun browserRestoreKeys(preferences: SharedPreferences): Set<String> = buildSet {
    add("unblocked_origins")
    add(BrowserProtectedMedia.ALLOWED_ORIGINS)
    add("recent_visits")
    BrowserContentSettings().write({ key, _ -> add(key) }, { key, _ -> add(key) })
    addAll(preferences.all.keys.filter { it.startsWith(browserSitePermissionPrefix) })
}

private fun captureBrowserPreferences(context: Context, pending: File) {
    val preferences = browserContentPreferences(context)
    val values = preferences.all
    val json = JSONObject()
    for (key in browserRestoreKeys(preferences)) {
        when (val value = values[key]) {
            null -> Unit
            is Set<*> -> json.put(key, JSONArray(value.toList()))
            is String, is Boolean -> json.put(key, value)
            else -> error("Unexpected browser preference type")
        }
    }
    val bytes = json.toString().toByteArray(Charsets.UTF_8)
    require(bytes.size <= browserJournalBytes)
    writeTransferRecord(File(pending, "original-browser.json"), bytes)
}

private const val browserJournalBytes = 16 * 1024 * 1024

private fun rollbackBrowserPreferences(context: Context, pending: File) {
    val json = File(pending, "original-browser.json").inputStream().use {
        JSONObject(readControlBytes(it, browserJournalBytes).toString(Charsets.UTF_8))
    }
    val preferences = browserContentPreferences(context)
    val editor = preferences.edit()
    browserRestoreKeys(preferences).forEach { editor.remove(it) }
    for (key in json.keys()) {
        when (val value = json.get(key)) {
            is Boolean -> editor.putBoolean(key, value)
            is String -> editor.putString(key, value)
            is JSONArray -> editor.putStringSet(key, json.strings(key).toSet())
            else -> error("Invalid browser rollback record")
        }
    }
    check(editor.commit())
}

internal fun captureUnifiedBrowser(context: Context, pending: File) {
    captureProfilePresence(pending, File(context.dataDir, "app_webview"))
    captureBrowserPreferences(context, pending)
}

internal fun applyUnifiedBrowser(context: Context, pending: File) {
    val manifest = browserManifest(pending)
    val permissions = validateBrowserSettings(manifest)
    installControlProfile(pending, File(context.dataDir, "app_webview")) {
        applyBrowserManifest(context, manifest, permissions)
    }
}

internal fun rollbackUnifiedBrowser(context: Context, pending: File) {
    rollbackControlProfile(pending, File(context.dataDir, "app_webview"))
    rollbackBrowserPreferences(context, pending)
}

internal fun removeControlTree(file: File) {
    if (!Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
        override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }
        override fun postVisitDirectory(path: Path, error: java.io.IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }
    })
}


internal fun pendingSettingsImport(context: Context) = File(context.noBackupFilesDir, "control-settings-restore")

internal fun pendingSettingsImportWhenUnlocked(context: Context): File? =
    if (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) null
    else pendingSettingsImport(context)

internal fun readCommittedSettingsString(pending: File?, key: String, read: () -> String?): String? =
    CommittedPhoneSettings.read(pending, original = { original ->
        // A failed recovery can leave live preferences partially updated.
        runCatching {
            original.inputStream().use { readControlJson(it, 64 * 1024).optionalString(key) }
        }.getOrNull()
    }, current = read)

private fun settingsDeviceMarker(context: Context) =
    File(deviceStorage(context).noBackupFilesDir, "control-settings-recovery")

internal fun tunnelProviderBeforeSettingsRecovery(context: Context, pending: File?, read: () -> String?): String? =
    CommittedPhoneSettings.access {
        val marker = if (pending == null) settingsDeviceMarker(context) else null
        if (marker == null || !CommittedPhoneSettings.markerPresent(marker)) {
            readCommittedSettingsString(pending, "tunnelProvider", read)
        } else {
            runCatching { marker.inputStream().use { readControlBytes(it, 16).toString(Charsets.US_ASCII) } }.getOrNull()
        }
    }

internal fun settingsRouteRecoveryRequired(context: Context): Boolean =
    settingsRouteRecoveryRequired(context, pendingSettingsImportWhenUnlocked(context))

internal fun settingsRouteRecoveryRequired(context: Context, pending: File?): Boolean = CommittedPhoneSettings.access {
    settingsDeviceRecoveryRequired(settingsDeviceMarker(context), pending)
}

private const val settingsEditMarker = "settings-edit"
private const val cloudflareRemovalMarker = "remove-cloudflare"

internal fun stageSettingsImport(context: Context, settings: JSONObject, settingsEdit: Boolean = false,
    removeCloudflare: Boolean = false,
) {
    require(!removeCloudflare || settingsEdit && settings.length() == 0)
    val pending = pendingSettingsImport(context)
    check(!pending.exists())
    val cache = File(context.cacheDir, "control-import")
    check(cache.isDirectory || cache.mkdir())
    val stage = Files.createTempDirectory(cache.toPath(), "settings-").toFile()
    val bytes = settings.toString().toByteArray(Charsets.UTF_8)
    try {
        writeTransferRecord(File(stage, "settings.json"), bytes)
        if (settingsEdit) writeTransferRecord(File(stage, settingsEditMarker), byteArrayOf(1))
        if (removeCloudflare) writeTransferRecord(File(stage, cloudflareRemovalMarker), byteArrayOf(1))
        Files.move(stage.toPath(), pending.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    } finally {
        bytes.fill(0)
        runCatching { removeControlTree(stage) }
    }
}

private fun captureControlSettings(
    context: Context,
    records: Map<String, Int>,
    integrations: Map<String, String?>,
    includeBrowserContent: Boolean,
    includeLocalApps: Boolean = false,
): ByteArray {
    val files = ControlStorage(context)
    val credentials = JSONObject()
    for ((name, limit) in records) {
        files.read(name, limit)?.let { bytes ->
            try { credentials.put(name, java.util.Base64.getEncoder().encodeToString(bytes)) }
            finally { bytes.fill(0) }
        }
    }
    val selection = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE)
    val theme = context.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE)
    val tunnel = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
    val settings = JSONObject().put("originalCredentials", credentials)
        .putIntegrations(integrations)
        .put("browserBackend", BrowserBackend.read(selection))
        .put("disableBuiltInBrowser", selection.getBoolean(BROWSER_DISABLE_BUILT_IN, true))
        .put("browserBackendRevision", selection.getString(BROWSER_BACKEND_REVISION, null) ?: INITIAL_BROWSER_REVISION)
        .put(PhoneHistoryLimit.SETTINGS_KEY, phoneHistoryLimit(context))
        .putAgentRequestPreferences(AgentRequestSettings(context).snapshot())
        .put("theme", theme.getString("theme", null))
        .put("tunnelProvider", tunnel.getString("provider", null))
        .put("cloudflareMode", tunnel.getString("cloudflareMode", null))
        .put("originalLocalEndpoint", tunnel.getString("localEndpoint", null))
        .put("selectedTargets", selection.getStringSet("rc.setup.selectedTargets", null)?.let { JSONArray(it) })
    if (includeLocalApps) settings.put("localAppsEnabled", LocalApps.isEnabled(context))
    if (includeBrowserContent) settings.put(BROWSER_CONTENT_SETTINGS_FIELD,
        writeBrowserContentBackup(JSONObject(), readBrowserContentPreferences(browserContentPreferences(context))))
    if (selection.contains("rc.setup.selectedShizukuUid")) settings.put("selectedShizukuUid", selection.getInt("rc.setup.selectedShizukuUid", -1))
    if (selection.contains("rc.rootSelected")) settings.put("rootSelected", selection.getBoolean("rc.rootSelected", false))
    if (selection.contains(ROOT_REQUESTED_PREFERENCE))
        settings.put("rootRequested", selection.getBoolean(ROOT_REQUESTED_PREFERENCE, false))
    return settings.toString().toByteArray(Charsets.UTF_8)
}

// Each preference file must finish its disk write before the transaction can commit.
private fun writeBrowserAndAgentPreferences(context: Context, settings: JSONObject, restoring: Boolean = false) {
    if (settings.has(PhoneHistoryLimit.SETTINGS_KEY)) {
        check(historyPreferences(context).edit().putInt(PhoneHistoryLimit.SETTINGS_KEY, settings.historyLimit()).commit())
    }
    val browser = settings.optionalString("browserBackend")
    if (browser != null || settings.has("disableBuiltInBrowser")) {
        val selection = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE)
        val editor = selection.edit()
        if (browser != null) {
            BrowserBackend.write(editor, browser)
            if (restoring) {
                editor.putString(BROWSER_BACKEND_REVISION, settings.optionalString("browserBackendRevision") ?: INITIAL_BROWSER_REVISION)
            } else if (BrowserBackend.read(selection) != browser) {
                editor.putString(BROWSER_BACKEND_REVISION, java.util.UUID.randomUUID().toString().replace("-", ""))
            }
        }
        if (settings.has("disableBuiltInBrowser")) {
            editor.putBoolean(BROWSER_DISABLE_BUILT_IN, settings.flag("disableBuiltInBrowser"))
        }
        check(editor.commit())
    }
    settings.optJSONObjectOrMissing(BROWSER_CONTENT_SETTINGS_FIELD)?.let {
        check(browserContentPreferences(context).edit().putBrowserContentSettings(readBrowserContentBackup(it)).commit())
    }
    if (settings.has("agentRequestsEnabled") || settings.has("agentRequestOverlaysEnabled")) {
        val preferences = context.getSharedPreferences(AgentRequestSettings.PREFERENCES, Context.MODE_PRIVATE).edit()
        if (settings.has("agentRequestsEnabled")) {
            preferences.putBoolean(AgentRequestSettings.ENABLED, settings.flag("agentRequestsEnabled"))
        }
        if (settings.has("agentRequestOverlaysEnabled")) {
            preferences.putBoolean(AgentRequestSettings.OVERLAY, settings.flag("agentRequestOverlaysEnabled"))
        }
        check(preferences.commit())
    }
}

internal fun restoreLocalAppsPreference(context: Context, settings: JSONObject) {
    if (settings.has("localAppsEnabled")) LocalApps.setEnabled(context, settings.flag("localAppsEnabled"))
}

private fun writeTransferPreferences(context: Context, settings: JSONObject, restoring: Boolean = false) {
    restoreLocalAppsPreference(context, settings)
    writeBrowserAndAgentPreferences(context, settings, restoring)
    val selection = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE).edit()
    selection.putStringSet("rc.setup.selectedTargets", if (settings.has("selectedTargets")) settings.strings("selectedTargets").toSet() else null)
    if (settings.has("selectedShizukuUid")) selection.putInt("rc.setup.selectedShizukuUid", settings.getInt("selectedShizukuUid"))
    else selection.remove("rc.setup.selectedShizukuUid")
    if (settings.has("rootSelected")) selection.putBoolean("rc.rootSelected", settings.flag("rootSelected"))
    else selection.remove("rc.rootSelected")
    if (settings.has("rootRequested")) selection.putBoolean(ROOT_REQUESTED_PREFERENCE, settings.flag("rootRequested"))
    else selection.remove(ROOT_REQUESTED_PREFERENCE)
    check(selection.commit())
    check(context.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE).edit()
        .putString("theme", settings.optionalString("theme")).commit())
    check(deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE).edit()
        .putString("provider", settings.optionalString("tunnelProvider"))
        .putString("cloudflareMode", settings.optionalString("cloudflareMode"))
        .putString("localEndpoint", if (restoring) settings.optionalString("originalLocalEndpoint")
            else settings.optJSONObjectOrMissing("localEndpoint")?.toLocalMcpEndpoint()?.toSettingsJson()?.toString()).commit())
}

private fun restoreOriginalSettings(context: Context, records: Set<String>, bytes: ByteArray) {
    val original = bytes.inputStream().use { readControlJson(it, 64 * 1024) }
    val credentials = original.getJSONObject("originalCredentials")
    val files = ControlStorage(context)
    for (name in records) {
        val encoded = credentials.optionalString(name)
        if (encoded == null) files.remove(name)
        else {
            val raw = java.util.Base64.getDecoder().decode(encoded)
            try { files.write(name, raw) } finally { raw.fill(0) }
        }
    }
    writeTransferPreferences(context, original, restoring = true)
    val integrations = original.integrationOptIns()
    if (integrations.isNotEmpty()) AndroidMcpClient.get(context).writeSettingsOptIns(integrations, restoring = true)
}

private fun JSONObject.putIntegrations(integrations: Map<String, String?>): JSONObject {
    if (integrations.isNotEmpty()) {
        put("integrationOptIns", JSONArray(integrations.map { (id, identity) ->
            JSONObject().put("id", id).put("identity", identity)
        }))
    }
    return this
}

private fun JSONObject.integrationOptIns(): Map<String, String?> {
    val changes = optJSONArray("integrationOptIns") ?: return emptyMap()
    return (0 until changes.length()).associate { index ->
        val entry = changes.getJSONObject(index)
        entry.string("id") to entry.optionalString("identity")
    }.also { require(it.size == changes.length()) }
}

private fun hasRestoreBlockingBackgroundGrant(context: Context) =
    BridgeAvailabilityService.profileId(context) != null || BackgroundRunStore(context).hasUnrevokedGrant()

internal fun canRotateLocalClientToken(context: Context): Boolean =
    PhoneSession.current == null && !dev.aicore.app.phone.crossapp.CrossAppSessionService.ownsSession &&
        PhoneTunnel.state == PhoneTunnel.State.STOPPED && controlToolDataRestoreAllowed(context)

internal fun controlToolDataRestoreAllowed(context: Context) = canRestoreControlToolData(
    backgroundGrant = hasRestoreBlockingBackgroundGrant(context),
    listenerRunning = PhoneBridgeNative.isRunning(),
)

internal fun stageAppDataImport(context: Context, directory: File) {
    check(controlToolDataRestoreAllowed(context))
    val pending = pendingSettingsImport(context)
    check(!pending.exists())
    Files.move(directory.toPath(), pending.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    syncTransferDirectory(requireNotNull(pending.parentFile))
}

// The settings lock excludes every production listener start through
// PhoneBridgeAuthentication. Never acquire LocalPhoneBridge's monitor here.
private fun requireCloudflareRemovalIdle(context: Context) {
    check(context.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
    check(canRotateLocalClientToken(context) && !BridgeAvailabilityService.restoringSession())
}

private fun <T> withCloudflareRemovalRecords(context: Context,
    records: Map<String, Int>, action: (Map<String, ByteArray?>) -> T,
): T {
    val values = mutableMapOf<String, ByteArray?>()
    try {
        val storage = ControlStorage(context)
        records.forEach { (name, limit) -> values[name] = storage.read(name, limit) }
        return action(values)
    } finally {
        values.values.forEach { it?.fill(0) }
    }
}

internal fun prepareCloudflareRemoval(context: Context): CloudflareRemovalSnapshot = CommittedPhoneSettings.access {
    requireCloudflareRemovalIdle(context)
    check(!pendingSettingsImport(context).exists() && !settingsRouteRecoveryRequired(context))
    TunnelConfigStore(context).withCloudflareRecords { records ->
        withCloudflareRemovalRecords(context, records) { values ->
            check(values.values.any { it != null })
            CloudflareRemovalSnapshot(values)
        }
    }
}

internal fun removeSavedCloudflareConnection(context: Context, confirmed: CloudflareRemovalSnapshot) =
    CommittedPhoneSettings.access {
        requireCloudflareRemovalIdle(context)
        check(!pendingSettingsImport(context).exists() && !settingsRouteRecoveryRequired(context))
        TunnelConfigStore(context).withCloudflareRecords { records ->
            withCloudflareRemovalRecords(context, records) { check(confirmed.consume(it)) }
            // Internal intent is staged with settings-edit BEFORE the existing atomic rename.
            // Null save values continue to mean "no change" everywhere else.
            stageSettingsImport(context, JSONObject(), settingsEdit = true, removeCloudflare = true)
            activateSettingsImport(context)
        }
    }

private fun applyCloudflareRemoval(context: Context, pending: File) = CommittedPhoneSettings.access {
    // Also required on launch recovery: never silently stop an intervening live session.
    requireCloudflareRemovalIdle(context)
    TunnelConfigStore(context).withCloudflareRecords { records ->
        val storage = ControlStorage(context)
        withSettingsDeviceMarker(settingsDeviceMarker(context), pending, PhoneTunnel.provider(context).name) {
            transactControlSettings(pending, File(context.cacheDir, "control-import"), {
                // Existing committed readers require the preference baseline during rollback.
                // Only the two CF records are captured; preferences are never written below.
                captureControlSettings(context, records, emptyMap(), includeBrowserContent = false)
            }, {
                records.keys.forEach(storage::remove)
                syncTransferDirectory(deviceStorage(context).noBackupFilesDir)
            }, { bytes ->
                val original = bytes.inputStream().use { readControlJson(it, 64 * 1024) }
                    .getJSONObject("originalCredentials")
                for (name in records.keys) {
                    val encoded = original.optionalString(name)
                    if (encoded == null) storage.remove(name) else {
                        val value = java.util.Base64.getDecoder().decode(encoded)
                        try { storage.write(name, value) } finally { value.fill(0) }
                    }
                }
                syncTransferDirectory(deviceStorage(context).noBackupFilesDir)
            })
        }
    }
}

internal fun persistPhoneSettings(
    context: Context,
    theme: smallthingz.ui.components.NativeThemeMode?,
    provider: TunnelProvider?,
    chatGpt: ChatGptTunnelConfig?,
    cloudflare: String?,
    integrations: Map<String, String?>,
    clientTokenRotation: ClientTokenRotation?,
    browserPreferences: PhoneBrowserPreferences? = null,
    requestPreferences: AgentRequestPreferences? = null,
    cloudflareOAuth: CloudflareOAuthConfig? = null,
    cloudflareMode: CloudflareConnectionMode? = null,
    historyLimit: Int? = null,
    localEndpoint: LocalMcpEndpoint? = null,
) {
    val settings = JSONObject()
        .put(PhoneHistoryLimit.SETTINGS_KEY, historyLimit)
        .putIntegrations(integrations)
        .put("theme", theme?.name)
        .put("browserBackend", browserPreferences?.let { checkNotNull(it.packageName) })
        .put("disableBuiltInBrowser", browserPreferences?.disableBuiltIn)
        .putAgentRequestPreferences(requestPreferences)
        .put("tunnelProvider", provider?.name)
        .put("localEndpoint", localEndpoint?.toSettingsJson())
        .put("cloudflareToken", cloudflare)
        .put("cloudflareOAuth", cloudflareOAuth?.toSettingsJson())
        .put("cloudflareMode", cloudflareMode?.name)
        .put("clientTokenRotation", clientTokenRotation?.bearer)
        .put("clientTokenPreviousProfile", clientTokenRotation?.previousProfileId)
    chatGpt?.let {
        settings.put("chatgpt", JSONObject()
            .put("tunnelId", it.tunnelId).put("apiKey", it.apiKey).put("organizationId", it.organizationId))
    }
    stageSettingsImport(context, settings, settingsEdit = true)
    activateSettingsImport(context)
}

internal fun isPendingPhoneSettingsEdit(context: Context) =
    File(pendingSettingsImport(context), settingsEditMarker).isFile

// Only a committed effective observation (including recovery-marker state)
// reaches the owner. Never listen to staged SharedPreferences writes: these
// can precede rollback or fail while the original values are still authoritative.
private data class CommittedPhoneSettingsEvent(
    val settings: PhonePollSettings,
    val recovering: Boolean,
)

private fun committedPhoneSettingsEvent(context: Context): CommittedPhoneSettingsEvent? = runCatching {
    CommittedPhoneSettings.access {
        val pending = pendingSettingsImportWhenUnlocked(context)
        CommittedPhoneSettingsEvent(
            phonePollSettings(context, browser = true, history = true),
            CommittedPhoneSettings.markerPresent(settingsDeviceMarker(context)) ||
                CommittedPhoneSettings.rollbackOriginal(pending) != null,
        )
    }
}.getOrNull()

internal fun activateSettingsImport(context: Context): String? {
    val before = committedPhoneSettingsEvent(context)
    try {
        return activateSettingsImportTransaction(context)
    } finally {
        val after = committedPhoneSettingsEvent(context)
        // Failure to inspect is an advisory refresh, never a permission.
        // changed() queues only; a nested caller's transaction lock is safe.
        if (before == null || after == null || before != after) PhoneCommittedSettingsEvents.changed()
    }
}

private fun activateSettingsImportTransaction(context: Context): String? {
    val pending = pendingSettingsImport(context)
    val settings = File(pending, "settings.json").inputStream().use { readControlJson(it, 64 * 1024) }
    if (File(pending, cloudflareRemovalMarker).isFile) {
        check(isPendingPhoneSettingsEdit(context) && settings.length() == 0)
        applyCloudflareRemoval(context, pending)
        return null
    }
    if (isPendingPhoneSettingsEdit(context)) {
        val integrations = settings.integrationOptIns()
        if (integrations.isNotEmpty() && !File(pending, "rollback").exists()) {
            // External Binder access is bounded and never holds the local settings/route transaction lock.
            try {
                AndroidMcpClient.get(context).verifySettingsOptIns(integrations)
            } catch (failure: Exception) {
                retireControlImport(pending, File(context.cacheDir, "control-import"))
                throw failure
            }
        }
        applySettingsImport(context, pending, settings, hasTools = false, settingsEdit = true)
        AgentRequestSettings(context).reconcile()
        if (settings.has("tunnelProvider") || settings.has("chatgpt") || settings.has("cloudflareToken") ||
            settings.has("cloudflareOAuth") || settings.has("cloudflareMode") || settings.has("localEndpoint")) {
            BridgeLifecycleReason.LOCAL_CONFIG_REFRESH.record(context)
            PhoneTunnel.refresh()
        }
        return null
    }
    validateControlSettings(settings)
    val prepared = settings.optionalString("preparedControllerBearer")
    val hasTools = File(pending, toolDataPayload).isDirectory
    if (hasTools) check(controlToolDataRestoreAllowed(context))
    else if (BridgeAvailabilityService.profileId(context) != null) BridgeAvailabilityService.disable(context, BridgeLifecycleReason.SETTINGS_IMPORT)
    val repository = PersonalAppsRepository(context)
    val hasRepository = hasTools && settings.has(personalAppsBackupKey)
    val previousRepository = try {
        if (hasTools) PhoneAppTools.withExclusiveData {
            // Do not take the native lifecycle lock while holding the tool-data gate.
            check(!hasRestoreBlockingBackgroundGrant(context))
            applySettingsImport(context, pending, settings, hasTools)
        } else applySettingsImport(context, pending, settings, hasTools)
    } finally {
        if (hasRepository) runCatching { repository.cleanupRetiredBackups() }
    }
    if (hasRepository) repository.notifyBackupRestored(previousRepository)
    AgentRequestSettings(context).reconcile()
    runCatching { PhoneTunnel.refresh() }
    return prepared
}

private fun applySettingsImport(
    context: Context, pending: File, settings: JSONObject, hasTools: Boolean, settingsEdit: Boolean = false,
) = CommittedPhoneSettings.access {
    val apps = BrowserAppStore(context)
    val unified = hasTools && isPendingUnifiedImport(context)
    val files = context.filesDir.canonicalFile
    val repository = PersonalAppsRepository(context)
    val repositoryBackup = if (hasTools) repository.readBackup(settings) else null
    var previousRepository: String? = null
    val store = RememberedControllerStore(context)
    val tunnel = TunnelConfigStore(context)
    val integrations = if (settingsEdit) settings.integrationOptIns() else emptyMap()
    val mcp = integrations.takeIf { it.isNotEmpty() }?.let { AndroidMcpClient.get(context) }
    // Cold-start metadata reads and private tunnel seeding use these same store locks.
    store.withTransferRecords { controllerRecords ->
        tunnel.withTransferRecords { tunnelRecords ->
            val records = controllerRecords + tunnelRecords
            val transaction = { repositoryRestore: PersonalAppsRepository.BackupRestore? ->
                repositoryRestore?.checkForwardResume(File(context.cacheDir, "control-import"))
                transactControlSettings(pending, File(context.cacheDir, "control-import"), {
                    if (unified) captureUnifiedBrowser(context, pending)
                    if (hasTools) captureOriginalToolData(pending, files)
                    repositoryRestore?.capture()
                    captureControlSettings(context, records, mcp?.currentOptIns(integrations.keys).orEmpty(),
                        includeBrowserContent = settings.has(BROWSER_CONTENT_SETTINGS_FIELD),
                        includeLocalApps = settings.has("localAppsEnabled"))
                }, {
                    if (settingsEdit) settings.optionalString("clientTokenRotation")?.let { token ->
                        check(canRotateLocalClientToken(context))
                        store.rotateLocalClientCredential(context.getString(dev.aicore.app.R.string.rc_controller_local),
                            ClientTokenRotation(token, settings.optionalString("clientTokenPreviousProfile")))
                    }
                    if (hasTools) applyControlToolData(pending, files, apps::stageLegacyForFullRestore)
                    previousRepository = repositoryRestore?.apply()
                    settings.optJSONObjectOrMissing("chatgpt")?.let {
                        val config = chatGpt(it)
                        check(tunnel.saveChatGpt(if (settingsEdit) config.keepOrganizationFrom(tunnel.chatGptForExport()) else config))
                    }
                    settings.optionalString("cloudflareToken")?.let { connector ->
                        if (!settingsEdit || tunnel.cloudflareToken() != connector) check(tunnel.saveCloudflare(connector))
                    }
                    settings.optJSONObjectOrMissing("cloudflareOAuth")?.let {
                        tunnel.saveCloudflareOAuth(cloudflareOAuthConfig(it), freshGeneration = !settingsEdit)
                    }
                    settings.optJSONObjectOrMissing("nativeController")?.let { store.restoreForImport(controller(it), native = true) }
                    settings.optJSONObjectOrMissing("controller")?.let { store.restoreForImport(controller(it), native = false) }
                    if (settingsEdit) {
                        writeBrowserAndAgentPreferences(context, settings)
                        settings.optionalString("theme")?.let {
                            check(context.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE).edit()
                                .putString("theme", it).commit())
                        }
                        val provider = settings.optionalString("tunnelProvider")?.let(TunnelProvider::valueOf)
                        val mode = settings.optionalString("cloudflareMode")?.let(CloudflareConnectionMode::valueOf)
                        val local = settings.optJSONObjectOrMissing("localEndpoint")?.toLocalMcpEndpoint()?.forListener()
                        if (provider != null || mode != null || local != null) {
                            val preferences = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
                            if (provider == TunnelProvider.LOCAL && local == null) preferences.storedLocalEndpoint().forListener()
                            val editor = preferences.edit()
                            provider?.let { editor.putString("provider", it.name) }
                            mode?.let { editor.putString("cloudflareMode", it.name) }
                            local?.let { editor.putString("localEndpoint", it.toSettingsJson().toString()) }
                            check(editor.commit())
                        }
                    } else writeTransferPreferences(context, settings)
                    if (unified) applyUnifiedBrowser(context, pending)
                    mcp?.writeSettingsOptIns(integrations)
                }, {
                    if (hasTools) rollbackControlToolData(pending, files, apps::rollbackLegacyFullRestore)
                    repositoryRestore?.rollback()
                    restoreOriginalSettings(context, records.keys, it)
                    if (unified) rollbackUnifiedBrowser(context, pending)
                })
            }
            withSettingsDeviceMarker(settingsDeviceMarker(context), pending, PhoneTunnel.provider(context).name) {
                when {
                    hasTools -> apps.withFullRestoreLock {
                        repository.withBackupRestore(pending, repositoryBackup, transaction)
                    }
                    mcp != null -> mcp.withSettingsOptInTransaction { transaction(null) }
                    else -> transaction(null)
                }
            }
        }
    }
    previousRepository
}

internal fun controlSettingsBackup(context: Context, transientBearer: String?): JSONObject = CommittedPhoneSettings.access {
    check(!settingsRouteRecoveryRequired(context, pendingSettingsImport(context))) {
        "Control settings must finish recovery before export"
    }
    val selection = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE)
    val settings = JSONObject().put("format", "control-settings").put("schemaVersion", 1)
        .put("theme", PhoneTheme.mode(context).name)
        .put("localAppsEnabled", LocalApps.isEnabled(context))
        .put("browserBackend", BrowserBackend.read(selection))
        .put("disableBuiltInBrowser", selection.getBoolean(BROWSER_DISABLE_BUILT_IN, true))
        .put(BROWSER_CONTENT_SETTINGS_FIELD,
            writeBrowserContentBackup(JSONObject(), readBrowserContentPreferences(browserContentPreferences(context))))
        .put(PhoneHistoryLimit.SETTINGS_KEY, phoneHistoryLimit(context))
        .putAgentRequestPreferences(AgentRequestSettings(context).snapshot())
        .put("selectedTargets", selection.getStringSet("rc.setup.selectedTargets", null)?.sorted()?.let { JSONArray(it) })
        .put("rootSelected", selection.getBoolean("rc.rootSelected", false))
        .put("rootRequested", selection.getBoolean(ROOT_REQUESTED_PREFERENCE,
            selection.getBoolean("rc.rootSelected", false)))
        .put("selectedShizukuUid", selection.getInt("rc.setup.selectedShizukuUid", -1).takeIf(::isShizukuBrokerUid))
        .put("tunnelProvider", PhoneTunnel.provider(context).name)
        .put("cloudflareMode", TunnelConfigStore(context).cloudflareMode().name)
    val store = RememberedControllerStore(context)
    for (native in listOf(false, true)) {
        store.credentialsForExport(native)?.let { credential ->
            val profile = credential.profile
            settings.put(if (native) "nativeController" else "controller", JSONObject()
                .put("id", profile.id).put("label", profile.label)
                .put("kind", profile.kind.name).put("origin", profile.origin).put("bearer", credential.bearer))
        }
    }
    transientBearer?.let { settings.put("preparedControllerBearer", it) }
    val tunnel = TunnelConfigStore(context)
    settings.put("localEndpoint", tunnel.storedLocalEndpoint().toSettingsJson())
    tunnel.chatGptForExport()?.let { config ->
        settings.put("chatgpt", JSONObject().put("tunnelId", config.tunnelId).put("apiKey", config.apiKey)
            .put("organizationId", config.organizationId))
    }
    tunnel.cloudflareTokenForExport()?.let { settings.put("cloudflareToken", it) }
    tunnel.cloudflareOAuthForExport()?.let { settings.put("cloudflareOAuth", it.config.toSettingsJson()) }
    settings
}
