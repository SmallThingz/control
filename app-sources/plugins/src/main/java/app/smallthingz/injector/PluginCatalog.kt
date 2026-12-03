package app.smallthingz.injector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

class PluginCatalog(private val context: Context) {
    private val prefs = context.getSharedPreferences("plugin-catalogs", Context.MODE_PRIVATE)
    private val releases = GithubReleaseResolver { document(it) }
    private val indexes = CatalogIndexReader { bytes(it) }
    private val http by lazy {
        synchronized(lock) {
            caches.getOrPut(context.cacheDir.canonicalPath) {
                CatalogHttpCache(File(context.cacheDir, "catalog-http-public-v2"), CatalogHttpsAdapter())
            }
        }
    }
    private val listings by lazy { CatalogListingReader(http) }
    private val packages by lazy {
        CatalogZipCache(File(context.cacheDir, "catalog-zip-v1"), PluginStore.ARCHIVE_LIMIT)
    }

    fun sources(): List<CatalogSource> = decodeCatalogSources(DEFAULT_CATALOG, prefs.getString("pinned-sources", "[]") ?: "[]")

    fun addSource(url: String) = addSource(url, null)

    internal fun addSource(url: String, control: CatalogReplacementControl?) {
        val address = catalogHttps(URI(url.trim())).toString()
        require(address != DEFAULT_CATALOG.url) { "The default catalog is already included." }
        val uri = indexes.resolve(URI(address))
        val bytes = bytes(uri)
        CatalogDocument.parse(bytes.toString(Charsets.UTF_8))
        val source = CatalogSource(address, uri.toString(), catalogDigest(bytes))
        val publish = {
            synchronized(lock) {
                require(sources().none { it.url == address }) { "Catalog already added." }
                require(sources().size <= 32) { "Too many catalogs." }
                saveSources(sources() + source)
            }
        }
        if (control == null) publish() else control.authorized(publish)
    }

    fun removeSource(url: String) = synchronized(lock) {
        saveSources(removeCatalogSource(DEFAULT_CATALOG, sources(), url))
    }

    private fun saveSources(sources: List<CatalogSource>) {
        val saved = JSONArray()
        sources.filterNot { it.builtin }.forEach {
            saved.put(JSONObject().put("url", it.url).put("documentUrl", it.documentUrl).put("sha256", it.sha256))
        }
        val previous = prefs.getString("pinned-sources", "[]")
        if (!prefs.edit().putString("pinned-sources", saved.toString()).commit()) {
            prefs.edit().putString("pinned-sources", previous).apply()
            error("Could not save catalogs.")
        }
    }

    /** Refreshes the available index only; never writes sources or changes installed plugins. */
    fun load(source: CatalogSource): List<CatalogEntry> = loadListing(source).entries

    /** Disk only; paint this first, then call loadListing once on the caller's worker. */
    fun cachedListing(source: CatalogSource): CatalogListing? = listings.cached(source)

    /** One revalidation chain. A usable stale listing is data, not a generic load error. */
    fun loadListing(source: CatalogSource): CatalogListing = listings.load(source)

    fun manifest(entry: CatalogEntry): PluginManifest {
        val verified = releases.resolve(entry.release)
        return PluginManifest.parse(document(verified.manifestUri, 65536))
    }

    internal fun manifestDocument(entry: CatalogEntry): JSONObject {
        val raw = document(releases.resolve(entry.release).manifestUri, 65536)
        PluginManifest.parse(raw)
        return JSONObject(raw)
    }

    internal fun installFromControl(entry: CatalogEntry, control: CatalogReplacementControl): InstalledPlugin {
        val verified = releases.resolve(entry.release)
        val expected = PluginManifest.parse(document(verified.manifestUri, 65536))
        return packages.use(verified.packageUri, entry.release, fetch = { write ->
            streamCatalogZip(verified.packageUri, http.backoff, write = write)
        }) { zip ->
            PluginStore(context).installFromControl(zip, expected, entry.release) { publish ->
                control.authorized { control.committing(publish) }
            }
        }
    }

    /** Browsing may use the same stale-on-error policy as the index; install verification stays strict. */
    internal fun discoveryManifestId(entry: CatalogEntry, diskOnly: Boolean,
        onStale: (CatalogHttpBytes) -> Unit): String? {
        fun read(uri: URI, limit: Int): String {
            val response = if (diskOnly) http.cached(uri, limit) ?: throw MissingCachedDocument()
                else http.get(uri, limit, allowStale = true)
            if (response.stale) onStale(response)
            return response.bytes.toString(Charsets.UTF_8)
        }
        return try {
            val release = GithubReleaseResolver { read(it, 1024 * 1024) }.resolve(entry.release)
            PluginManifest.parse(read(release.manifestUri, 65536)).id
        } catch (_: MissingCachedDocument) {
            null
        }
    }

    internal fun discoveryCommitRelation(comparison: CatalogCommitComparison, diskOnly: Boolean,
        onStale: (CatalogHttpBytes) -> Unit): CatalogCommitRelation = comparison.read(http, diskOnly, onStale)

    private class MissingCachedDocument : RuntimeException()

    fun icon(entry: CatalogEntry): Bitmap? {
        val path = entry.icon.path ?: return null
        val repository = URI(entry.release.repository).path.trim('/').removeSuffix(".git")
        val data = bytes(URI("https", "raw.githubusercontent.com", "/$repository/${entry.release.commit}/$path", null), 256 * 1024)
        require(catalogDigest(data) == entry.icon.sha256) { "Icon SHA-256 mismatch" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        require(bounds.outWidth in 1..512 && bounds.outHeight in 1..512) { "Icon must be at most 512 pixels." }
        return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size)) { "Unsupported catalog icon." }
    }

    fun install(entry: CatalogEntry, replace: Boolean = false, expectedManifest: PluginManifest? = null): InstalledPlugin =
        installVerified(entry, replace, expectedManifest, null)

    /** Checks the verified manifest before downloading the ZIP. Call on the review worker. */
    private fun checkPresentationReplacement(current: InstalledPlugin, entry: CatalogEntry, reviewed: PluginManifest,
                                             packageChangesOnly: Boolean) {
        checkEnabledPresentationTarget(current, packageChangesOnly)
        checkReplacementPublisher(current, entry.release)
        val verified = releases.resolve(entry.release)
        val raw = document(verified.manifestUri, 65536)
        require(PluginManifest.parse(raw) == reviewed) { "Catalog manifest changed since review." }
        requirePresentationOnlyManifest(current, reviewed, raw, packageChangesOnly)
    }

    internal fun replaceReviewed(entry: CatalogEntry, current: InstalledPlugin, reviewed: PluginManifest,
                                 control: CatalogReplacementControl? = null): InstalledPlugin {
        val generation = current.installationId
        val route = if (current.enabled) enabledCatalogReplacement(current.manifest, reviewed) else null
        if (route == EnabledCatalogReplacement.LIVE) return replaceLive(entry, reviewed, generation, control)
        val packageChangesOnly = route == EnabledCatalogReplacement.PACKAGE_CHANGES
        if (current.enabled) checkPresentationReplacement(current, entry, reviewed, packageChangesOnly)
        PluginRuntime(context).checkReplacement(reviewed.id, generation, current.enabled, packageChangesOnly)
        val next = installVerified(entry, true, reviewed, generation, current.enabled,
            control = control, packageChangesOnly = packageChangesOnly)
        if (packageChangesOnly) rebindMetadataRefresh(next)
        return next
    }

    /** Publication has completed. A scheduler error does not change the installation result. */
    private fun rebindMetadataRefresh(replacement: InstalledPlugin) {
        try {
            scheduleMetadataRefresh(PluginStore(context), replacement,
                catchUp = { PluginPackageChanges.reconcile(context, it) },
                interval = { PluginJobService.ensureInterval(context, it) })
        } catch (error: Exception) {
            android.util.Log.w("PluginCatalog", "Could not rebind plugin refresh after replacement", error)
        }
    }

    /** Only the explicit review of a changed, pinned payload calls this entry point. */
    private fun replaceLive(entry: CatalogEntry, reviewed: PluginManifest, expectedInstallationId: String,
        control: CatalogReplacementControl? = null): InstalledPlugin {
        require(reviewed.liveUpdate != null)
        return installVerified(entry, true, reviewed, expectedInstallationId, live = true, control = control)
    }

    internal fun replaceFromControl(request: ControlReplacement, control: CatalogReplacementControl): InstalledPlugin {
        val current = requireNotNull(PluginStore(context).get(request.id)) { "Plugin is no longer installed." }
        requireControlReplacementSource(current, request) { comparison ->
            var stale = false
            val relation = discoveryCommitRelation(comparison, false) { stale = true }
            if (stale) CatalogCommitRelation.UNKNOWN else relation
        }
        val entry = CatalogEntry(request.manifest.name, request.manifest.description, request.release, CatalogIcon())
        require(manifest(entry) == request.manifest) { "Pinned manifest differs from the reviewed manifest." }
        val next = replaceReviewed(entry, current, request.manifest, control)
        val active = PluginStore(context).get(request.id)
        check(catalogReplacementConfirmed(request.generation, next.installationId, active?.installationId,
            request.release, active?.sourcePin)) { "Replacement publication is unconfirmed." }
        return next
    }

    private fun installVerified(entry: CatalogEntry, replace: Boolean, expectedManifest: PluginManifest?,
        expectedInstallationId: String?, presentationOnly: Boolean = false, live: Boolean = false,
        control: CatalogReplacementControl? = null, packageChangesOnly: Boolean = false): InstalledPlugin {
        // The tag is mutable. Resolve it before every ZIP use, even when the bytes are already on disk.
        val verified = releases.resolve(entry.release)
        val expected = expectedManifest ?: PluginManifest.parse(document(verified.manifestUri, 65536))
        return packages.use(verified.packageUri, entry.release, fetch = { write ->
            streamCatalogZip(verified.packageUri, http.backoff, write = write)
        }) { zip ->
            if (live) {
                val runtime = PluginRuntime(context)
                val oldGeneration = requireNotNull(expectedInstallationId)
                return@use PluginStore(context).installChecked(zip, true, expected, oldGeneration, null, entry.release,
                    liveHandoff = { candidate, retain -> runtime.replaceLive(oldGeneration, candidate, retain, control) })
            }
            val publisher: ((() -> InstalledPlugin) -> InstalledPlugin)? = expectedInstallationId?.let { generation ->
                { publish ->
                    val commit = {
                        PluginRuntime(context).replaceInstallation(expected.id, generation, presentationOnly, packageChangesOnly, publish)
                    }
                    if (control == null) commit() else control.authorized(commit)
                }
            }
            PluginStore(context).installChecked(zip, replace, expected, expectedInstallationId, publisher, entry.release,
                presentationOnly, beforePublication = control?.let { access -> { access.committing {} } },
                packageChangesOnly = packageChangesOnly)
        }
    }

    private fun bytes(uri: URI, limit: Long = 1024 * 1024L): ByteArray =
        http.get(catalogHttps(uri), limit.toInt()).bytes

    private fun document(uri: URI, limit: Long = 1024 * 1024L) = bytes(uri, limit).toString(Charsets.UTF_8)

    companion object {
        val DEFAULT_CATALOG = CatalogSource(
            // This legacy identity is compared with persisted release pins. A repository rename
            // changes transport/documentation links, not the identity those checks already trust.
            "https://github.com/SmallThingz/injector-plugins",
            "https://raw.githubusercontent.com/ItsMeSamey/control-apps/4b1fc9e8cd4130a7ad374633712cf9584cf6d1e5/catalog.json",
            "0d3afbaa9702e79654aea2034ca9c6f56bb6935e3a83c64c14feafefbad38969", true)
        private val lock = Any()
        private val caches = mutableMapOf<String, CatalogHttpCache>()
    }
}

/** The scheduler and the dispatched hook each recheck their generation; never hold a run claim here. */
internal fun scheduleMetadataRefresh(store: PluginStore, replacement: InstalledPlugin,
                                     catchUp: (InstalledPlugin) -> Unit, interval: (InstalledPlugin) -> Unit) {
    val current = store.get(replacement.manifest.id) ?: return
    if (!store.allowsRefresh(current, replacement.installationId)) return
    if (current.manifest.triggers.packageChanges) catchUp(current)
    else interval(current)
}

internal fun verifyCatalogPackageHash(actual: String, release: GithubReleasePin) {
    require(actual.equals(release.sha256, true)) { "Package SHA-256 mismatch" }
}

private class CatalogDocumentFailure(cause: RuntimeException) : IllegalArgumentException(cause.message, cause)

/** A configured catalog is a trusted, changing index; each listed release still needs full pins. */
internal class CatalogIndexReader(private val bytes: (URI) -> ByteArray) {
    fun load(source: CatalogSource): List<CatalogEntry> {
        // documentUrl/sha256 describe the Add snapshot, not a permanent allowlist of releases.
        // Resolve afresh, then read one commit's index without mutating the configured source.
        val data = read(resolve(URI(source.url)))
        return try { CatalogDocument.parse(data.toString(Charsets.UTF_8)).entries }
        catch (failure: RuntimeException) { throw CatalogDocumentFailure(failure) }
    }

    fun resolve(uri: URI): URI {
        catalogHttps(uri)
        if (!uri.host.equals("github.com", true)) return uri
        require(uri.query == null && uri.port == -1) { "Enter a GitHub repository URL." }
        val match = Regex("/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?").matchEntire(uri.path)
            ?: error("Enter a GitHub repository URL or a raw catalog file URL.")
        val (owner, name) = match.destructured
        require(owner !in listOf(".", "..") && name !in listOf(".", ".."))
        val base = "https://api.github.com/repos/$owner/$name"
        val branch = JSONObject(read(URI(base)).toString(Charsets.UTF_8)).getString("default_branch")
        val commitUri = URI("https", "api.github.com", "/repos/$owner/$name/commits/$branch", null)
        val commit = JSONObject(read(commitUri).toString(Charsets.UTF_8)).getString("sha")
        require(commit.matches(Regex("[a-fA-F0-9]{40}"))) { "Invalid GitHub commit." }
        return URI("https://raw.githubusercontent.com/$owner/$name/$commit/catalog.json")
    }

    private fun read(uri: URI): ByteArray = bytes(catalogHttps(uri)).also {
        // The production transport also enforces this limit while streaming, before allocation.
        require(it.size <= 1024 * 1024) { "Catalog is too large" }
    }
}

/** One operational notice at most: stale data and an optional server retry time. */
data class CatalogListing(val entries: List<CatalogEntry>, val stale: Boolean, val retryAtMillis: Long? = null, val refreshError: String? = null)

internal class CatalogListingReader(private val cache: CatalogHttpCache) {
    private class Missing(val http: CatalogHttpException? = null) : RuntimeException()
    fun cached(source: CatalogSource): CatalogListing? = try { read(source, true) } catch (_: Missing) { null }
    fun load(source: CatalogSource): CatalogListing = read(source, false)
    private fun read(source: CatalogSource, diskOnly: Boolean): CatalogListing = try {
        readCurrent(source, diskOnly)
    } catch (failure: Exception) {
        val eligible = if (failure is Missing) failure.http?.let(cache::mayUsePrevious) ?: true
            else cache.mayUsePrevious(failure) || failure is CatalogDocumentFailure
        if (!eligible) cache.listingSnapshots.invalidate(source)
        val previous = if (eligible) cache.listingSnapshots.read(source) else null
        if (previous == null) throw failure
        val http = if (failure is Missing) failure.http else failure as? CatalogHttpException
        if (failure is Missing && http == null) previous else previous.copy(
            refreshError = cache.refreshError(http ?: failure),
            retryAtMillis = listOfNotNull(previous.retryAtMillis, http?.retryAtMillis).maxOrNull(),
        )
    }

    private fun readCurrent(source: CatalogSource, diskOnly: Boolean): CatalogListing {
        var stale = false
        var retryAt: Long? = null
        var refreshError: String? = null
        val responses = mutableListOf<CatalogHttpBytes>()
        val reader = CatalogIndexReader { uri ->
            val result = if (diskOnly) cache.cached(uri) ?: throw Missing(cache.pendingFailure(uri)) else cache.get(uri, allowStale = true)
            if (!diskOnly && result.receipts == null) cache.listingSnapshots.invalidate(source)
            responses += result
            stale = stale || result.stale
            result.retryAtMillis?.let { retryAt = maxOf(retryAt ?: it, it) }
            if (refreshError == null) refreshError = result.refreshError
            result.bytes
        }
        val entries = reader.load(source)
        if (!diskOnly) cache.listingSnapshots.save(source, responses.last().bytes,
            if (responses.any { it.receipts == null }) null else responses.flatMap { it.receipts.orEmpty() })
        return CatalogListing(entries, stale, retryAt, refreshError)
    }
}
