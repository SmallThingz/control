package app.smallthingz.injector

import org.json.JSONObject
import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.PosixFilePermission
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipFile

data class InstalledPlugin(val manifest: PluginManifest, val directory: File, val stateDirectory: File, val enabled: Boolean,
    val sourcePin: GithubReleasePin? = null, internal val approvalId: String = directory.name,
    val refreshSuppressed: Boolean = false, val localProvenance: LocalPackageProvenance? = null) {
    internal val requestedOn: Boolean get() = enabled && !refreshSuppressed
    internal fun approvedBy(saved: String?) = saved == approvalId
    val installationId: String get() = directory.name
}

internal data class RepairDisable(val key: String, val generation: String, val boot: Int)

internal class ControllerRemovalBlocked : IllegalStateException("Confirm Disable before removing this controller.")

internal class PluginBusy : IllegalStateException("Plugin is busy")

internal class PluginInstallRejected(cause: Exception) : IllegalStateException("Package rejected before publication.", cause)
internal class PluginInstallCancelled : IllegalStateException("Installation access was revoked.")

private fun syncLocalPath(file: File) {
    FileChannel.open(file.toPath(), READ).use { it.force(true) }
}

class PluginStore internal constructor(private val root: File, private val context: Context?,
                                       private val syncLocalIndex: (File) -> Unit) {
    internal constructor(root: File, context: Context? = null) : this(root, context, ::syncLocalPath)
    constructor(context: Context) : this(File(context.filesDir, "plugins"), context.applicationContext)
    private val index = File(root, "installed")
    private val objects = File(root, "objects")
    private val states = File(root, "state")
    private val locks = File(root, "locks")

    init { listOf(index, objects, states, locks).forEach { check(it.mkdirs() || it.isDirectory) } }

    fun claimRun(id: String): Closeable {
        require(PluginManifest.validId(id))
        val path = File(locks, id).canonicalFile
        if (!synchronized(claims) { claims.add(path) }) throw PluginBusy()
        try {
            val file = RandomAccessFile(path, "rw")
            try {
                if (file.channel.tryLock() == null) throw PluginBusy()
                return object : Closeable {
                    private var closed = false
                    @Synchronized override fun close() {
                        if (closed) return
                        closed = true
                        try { file.close() } finally { synchronized(claims) { claims.remove(path) } }
                    }
                }
            } catch (e: Throwable) { file.close(); throw e }
        } catch (e: Throwable) { synchronized(claims) { claims.remove(path) }; throw e }
    }

    fun list(): List<InstalledPlugin> = synchronized(monitor) {
        index.list().orEmpty().filter { PluginManifest.validId(it) }.sorted().mapNotNull(::get)
    }

    fun get(id: String): InstalledPlugin? = synchronized(monitor) {
        require(PluginManifest.validId(id))
        val pointer = File(index, id)
        if (!pointer.exists()) return@synchronized null
        val lines = pointer.readLines()
        val (generation, state) = lines
        // Two-line pointers predate source recording. ZIP imports also have no verified publisher.
        val source = lines.getOrNull(2)?.let(::JSONObject)
        val local = source?.takeIf { it.has("localMiui") }?.let {
            require(it.length() == 1 && lines.size == 4)
            for (identity in listOf(generation, state, lines[3])) {
                require(UUID.fromString(identity).toString() == identity)
            }
            LocalPackageProvenance.parse(it.getJSONObject("localMiui")).also { provenance ->
                require(id == MIUI_RETENTION_ID && provenance.predecessorGeneration != generation)
            }
        }
        val pin = if (local == null) source?.let { GithubReleasePin.parse(it) } else null
        val directory = File(objects, generation)
        InstalledPlugin(PluginManifest.parse(File(directory, "plugin.json").readText()), directory,
            File(states, state), File(index, ".$state.enabled").exists(), pin, lines.getOrNull(3) ?: generation, refreshSuppressed(state), local)
    }

    // Keep automatic refresh intent outside the plugin's writable state and independent of restore proof.
    private fun refreshStop(state: String) = File(index, ".$state.refresh-stopped")

    private fun refreshSuppressed(state: String) = !Files.notExists(refreshStop(state).toPath(), NOFOLLOW_LINKS)

    internal fun refreshSuppressed(plugin: InstalledPlugin) = refreshSuppressed(plugin.stateDirectory.name)

    internal fun allowsRefresh(plugin: InstalledPlugin, generation: String) =
        plugin.enabled && plugin.installationId == generation && !refreshSuppressed(plugin)

    internal fun bootCandidates() = list().filter { it.manifest.triggers.boot && allowsRefresh(it, it.installationId) }

    internal fun suppressRefresh(plugin: InstalledPlugin) { refreshStop(plugin.stateDirectory.name).createNewFile() }

    internal fun resumeRefresh(plugin: InstalledPlugin) { Files.deleteIfExists(refreshStop(plugin.stateDirectory.name).toPath()) }

    fun setEnabled(id: String, enabled: Boolean) = synchronized(monitor) {
        val plugin = requireNotNull(get(id)) { "Unknown plugin" }
        val flag = File(index, ".${plugin.stateDirectory.name}.enabled")
        if (enabled) flag.createNewFile() else Files.deleteIfExists(flag.toPath())
        Unit
    }

    fun remove(id: String) {
        if (context != null) PluginRuntime(context).remove(id)
        else removeChecked(id, null) { false }
    }

    internal fun removeChecked(id: String, expectedGeneration: String?,
                               controllerRestored: (InstalledPlugin) -> Boolean) = claimRun(id).use {
        synchronized(monitor) {
            val plugin = requireNotNull(get(id)) { "Unknown plugin" }
            check(expectedGeneration == null || plugin.installationId == expectedGeneration) { "Installation changed." }
            check(!plugin.enabled) { "Disable the plugin before removing it" }
            if (plugin.manifest.inspectsSessionlessSettings && !controllerRestored(plugin)) throw ControllerRemovalBlocked()
            Files.delete(File(index, id).toPath())
            erase(plugin.directory)
            resumeRefresh(plugin)
            erase(plugin.stateDirectory)
        }
    }

    fun install(zip: InputStream, replace: Boolean = false): InstalledPlugin = installChecked(zip, replace, null)

    /** Preparation does not hold the access lock; authorization fences the claimed publication. */
    internal fun installFromControl(zip: InputStream,
        expected: PluginManifest? = null, verifiedPin: GithubReleasePin? = null,
        authorize: (() -> InstalledPlugin) -> InstalledPlugin?,
    ): InstalledPlugin = prepareInstallation(zip, false, expected, null, null, verifiedPin, controlAuthorization = authorize)

    internal fun installChecked(zip: InputStream, replace: Boolean, expected: PluginManifest?,
        expectedInstallationId: String? = null,
        publication: ((() -> InstalledPlugin) -> InstalledPlugin)? = null,
    ): InstalledPlugin = installChecked(zip, replace, expected, expectedInstallationId, publication, null)

    internal fun installChecked(zip: InputStream, replace: Boolean, expected: PluginManifest?,
        expectedInstallationId: String?, publication: ((() -> InstalledPlugin) -> InstalledPlugin)?,
        verifiedPin: GithubReleasePin?, presentationOnly: Boolean = false,
        liveHandoff: ((InstalledPlugin, () -> Unit) -> InstalledPlugin)? = null,
        beforePublication: (() -> Unit)? = null,
        packageChangesOnly: Boolean = false,
    ): InstalledPlugin = prepareInstallation(zip, replace, expected, expectedInstallationId, publication,
        verifiedPin, presentationOnly, liveHandoff, beforePublication = beforePublication,
        packageChangesOnly = packageChangesOnly)

    internal fun stageLocalMiui(request: LocalMiuiHandoff, provenance: LocalPackageProvenance,
                                handoff: (InstalledPlugin, () -> Unit) -> InstalledPlugin): InstalledPlugin {
        require(request.sha256 == provenance.sha256 && request.sourceCommit == provenance.sourceCommit &&
            request.installationId == provenance.predecessorGeneration &&
            request.predecessorSha256 == provenance.predecessorSha256 &&
            request.bootId == provenance.bootId && request.journalSha256 == provenance.journalSha256 &&
            request.bytes.size.toLong() in 1..ARCHIVE_LIMIT)
        return request.bytes.inputStream().use {
            prepareInstallation(it, true, null, provenance.predecessorGeneration, null, null,
                liveHandoff = handoff, localProvenance = provenance, localCodeOnly = request.codeOnly)
        }
    }

    /** The runtime holds the installation claim until its proof and publication are resolved. */
    internal fun publishLocalMiui(old: InstalledPlugin, candidate: InstalledPlugin): InstalledPlugin =
        publishLocalMiuiBound(old, candidate, null)

    internal fun publishLocalMiuiCodeOnly(record: LocalMiuiCodePublication): InstalledPlugin = synchronized(monitor) {
        val (old, candidate) = localMiuiCodeObjects(record)
        publishLocalMiuiBound(old, candidate, record.evidence)
    }

    private fun publishLocalMiuiBound(old: InstalledPlugin, candidate: InstalledPlugin,
                                    codeOnly: LocalMiuiCodeOnlyEvidence?): InstalledPlugin = synchronized(monitor) {
        val provenance = requireNotNull(candidate.localProvenance)
        val current = requireNotNull(get(MIUI_RETENTION_ID))
        check(current == old && current.enabled && current.stateDirectory.isDirectory) {
            "Reviewed MIUI installation changed before publication."
        }
        checkLocalMiuiPredecessor(current, provenance, codeOnly)
        check(candidate.manifest.id == MIUI_RETENTION_ID && candidate.enabled && candidate.sourcePin == null &&
            candidate.installationId != current.installationId && candidate.directory.parentFile == objects &&
            candidate.directory.isDirectory && candidate.approvalId == current.approvalId &&
            candidate.stateDirectory == current.stateDirectory && candidate.refreshSuppressed == current.refreshSuppressed) {
            "Staged MIUI package no longer matches the reviewed installation."
        }
        publishPointer(candidate)
        candidate
    }

    /** Reopen only the immutable local objects reserved for this code publication, without dispatch. */
    internal fun localMiuiCodeObjects(record: LocalMiuiCodePublication): Pair<InstalledPlugin, InstalledPlugin> = synchronized(monitor) {
        val b = record.binding
        val current = requireNotNull(get(MIUI_RETENTION_ID))
        check(current.enabled && current.refreshSuppressed && current.stateDirectory == File(states, b.state) &&
            current.stateDirectory.isDirectory && current.approvalId == b.approval && current.sourcePin == null)
        fun reopen(generation: String, provenance: LocalPackageProvenance): InstalledPlugin {
            val directory = File(objects, generation)
            check(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
            Files.walk(directory.toPath()).use { paths -> paths.forEach { path ->
                check(Files.isDirectory(path, NOFOLLOW_LINKS) || Files.isRegularFile(path, NOFOLLOW_LINKS))
                check(Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).none {
                    it in setOf(PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE)
                })
            } }
            val manifestFile = File(directory, "plugin.json")
            check(manifestFile.length() in 1..65536)
            val manifest = PluginManifest.parse(manifestFile.readText())
            check(manifest.id == MIUI_RETENTION_ID && manifest.backend == "root" && manifest.runtime == "shell" && manifest.session == null)
            return InstalledPlugin(manifest, directory, current.stateDirectory, true, null, b.approval, true, provenance)
        }
        val old = reopen(b.predecessorGeneration, record.oldProvenance)
        val candidate = reopen(b.generation, record.provenance)
        check(current == if (current.installationId == old.installationId) old else candidate)
        check(candidate.manifest.liveUpdate?.fromSha256 == BUDGET_MIUI_ZIP_SHA256 &&
            candidate.manifest.copy(liveUpdate = old.manifest.liveUpdate) == old.manifest &&
            candidate.manifest.liveUpdate?.inspect == old.manifest.liveUpdate?.inspect)
        old to candidate
    }

    /** Reopen only the retained objects bound to the durable reservation; this never publishes or dispatches. */
    internal fun localRecoveryObjects(record: LocalMiuiRecoveryRecord): Pair<InstalledPlugin, InstalledPlugin> =
        synchronized(monitor) {
            val current = requireNotNull(get(MIUI_RETENTION_ID)) { "MIUI installation is unavailable." }
            check(current.requestedOn && current.stateDirectory == File(states, record.state) &&
                Files.isDirectory(current.stateDirectory.toPath(), NOFOLLOW_LINKS) &&
                current.approvalId == record.approval) { "MIUI state or approval changed during recovery." }
            when (current.installationId) {
                record.before -> check(current.sourcePin == record.oldPin && current.localProvenance == null) {
                    "MIUI predecessor pin changed during recovery."
                }
                record.after -> check(current.sourcePin == null && current.localProvenance == record.provenance) {
                    "Published MIUI provenance changed during recovery."
                }
                else -> error("MIUI recovery belongs to another installation.")
            }
            fun reopen(generation: String, pin: GithubReleasePin?, provenance: LocalPackageProvenance?): InstalledPlugin {
                val directory = File(objects, generation)
                check(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) { "Retained MIUI package is missing." }
                Files.walk(directory.toPath()).use { paths ->
                    paths.forEach { path ->
                        check(Files.isDirectory(path, NOFOLLOW_LINKS) || Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                            "Retained MIUI package contains an unexpected file."
                        }
                        val permissions = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS)
                        check(permissions.none { it in setOf(PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE) }) {
                            "Retained MIUI package is writable."
                        }
                    }
                }
                val manifestFile = File(directory, "plugin.json")
                check(manifestFile.isFile && manifestFile.length() in 1..65536) { "Retained MIUI manifest is missing." }
                val manifest = PluginManifest.parse(manifestFile.readText())
                check(manifest.id == MIUI_RETENTION_ID && manifest.backend == "root" &&
                    manifest.runtime == "shell" && manifest.session == null) { "Retained MIUI identity changed." }
                manifest.ui?.validateDefaultSize()
                manifest.validateSettingsContract()
                val hooks = manifest.hooks
                listOfNotNull(hooks.enable, hooks.disable, hooks.run, hooks.configure, hooks.inspect,
                    manifest.liveUpdate?.inspect).distinct().forEach { hook ->
                    check(Files.isRegularFile(File(directory, hook).toPath(), NOFOLLOW_LINKS)) {
                        "Retained MIUI hook is missing."
                    }
                }
                return InstalledPlugin(manifest, directory, current.stateDirectory, true, pin, record.approval,
                    current.refreshSuppressed, provenance)
            }
            val old = reopen(record.before, record.oldPin, null)
            val candidate = reopen(record.after, null, record.provenance)
            check(candidate.manifest.liveUpdate?.fromSha256 == record.oldPin.sha256 &&
                candidate.manifest.copy(liveUpdate = old.manifest.liveUpdate) == old.manifest &&
                candidate.manifest.liveUpdate?.inspect == old.manifest.liveUpdate?.inspect) {
                "Retained MIUI manifest contract changed during recovery."
            }
            check(current == if (current.installationId == record.before) old else candidate) {
                "MIUI pointer differs from the recovery reservation."
            }
            old to candidate
        }

    internal fun confirmLocalDurability(plugin: InstalledPlugin) = synchronized(monitor) {
        check(plugin.localProvenance != null && get(MIUI_RETENTION_ID) == plugin) {
            "Published local MIUI pointer changed before durability confirmation."
        }
        syncLocalIndex(index)
    }

    private fun checkLocalMiuiPredecessor(current: InstalledPlugin, provenance: LocalPackageProvenance,
                                         codeOnly: LocalMiuiCodeOnlyEvidence? = null) {
        val allowedState = if (codeOnly == null) current.requestedOn else
            current.enabled && current.refreshSuppressed && current.sourcePin == null &&
                current.localProvenance?.sha256 == BUDGET_MIUI_ZIP_SHA256 &&
                provenance.predecessorSha256 == BUDGET_MIUI_ZIP_SHA256 &&
                current.stateDirectory.name == codeOnly.state && current.approvalId == codeOnly.approval
        check(current.manifest.id == MIUI_RETENTION_ID && allowedState &&
            current.installationId == provenance.predecessorGeneration &&
            current.matchesLocalMiuiPredecessor(provenance.predecessorSha256)) {
            "Local MIUI package does not match the reviewed predecessor."
        }
    }

    private fun prepareInstallation(zip: InputStream, replace: Boolean, expected: PluginManifest?,
        expectedInstallationId: String?, publication: ((() -> InstalledPlugin) -> InstalledPlugin)?,
        verifiedPin: GithubReleasePin?, presentationOnly: Boolean = false,
        liveHandoff: ((InstalledPlugin, () -> Unit) -> InstalledPlugin)? = null,
        controlAuthorization: ((() -> InstalledPlugin) -> InstalledPlugin?)? = null,
        beforePublication: (() -> Unit)? = null,
        packageChangesOnly: Boolean = false,
        localProvenance: LocalPackageProvenance? = null,
        localCodeOnly: LocalMiuiCodeOnlyEvidence? = null,
    ): InstalledPlugin {
        require(expectedInstallationId == null || replace)
        require(controlAuthorization == null || !replace && publication == null && liveHandoff == null && !presentationOnly)
        require(beforePublication == null || publication != null && liveHandoff == null)
        require(!packageChangesOnly || presentationOnly)
        if (presentationOnly) {
            require(expectedInstallationId != null && expected != null && publication != null && verifiedPin != null) {
                "A reviewed catalog package is required for an enabled presentation update."
            }
        }
        var archive: File? = null
        val directory = File(objects, UUID.randomUUID().toString())
        var published = false
        var publicationStarted = false
        try {
            val stagedArchive = File.createTempFile("import", ".zip", root)
            archive = stagedArchive
            stagedArchive.outputStream().use { output ->
                if (localProvenance == null) boundedCopy(zip, output, ARCHIVE_LIMIT)
                else {
                    val digest = MessageDigest.getInstance("SHA-256")
                    boundedCopy(zip, DigestOutputStream(output, digest), ARCHIVE_LIMIT)
                    require(digest.digest().joinToString("") { "%02x".format(it) } == localProvenance.sha256) {
                        "Local MIUI package SHA-256 changed."
                    }
                }
            }
            check(directory.mkdir())
            unpack(stagedArchive, directory)
            val manifestFile = File(directory, "plugin.json")
            require(manifestFile.isFile && manifestFile.length() <= 65536) { "Missing or oversized plugin.json" }
            val manifest = PluginManifest.parse(manifestFile.readText())
            manifest.ui?.validateDefaultSize()
            manifest.validateSettingsContract()
            require(expected == null || expected == manifest) { "Package differs from catalog manifest" }
            val h = manifest.hooks
            listOfNotNull(h.enable, h.disable, h.run, h.configure, manifest.liveUpdate?.inspect, manifest.session?.hook).distinct().forEach { path ->
                val hook = File(directory, path)
                require(hook.isFile) { "Missing hook $path" }
                if (manifest.runtime == "binary") check(hook.setExecutable(true, true))
            }
            if (manifest.runtime == "native") {
                listOf("enable" to h.enable, "run" to h.run, "disable" to h.disable).forEach { (event, hook) ->
                    if (hook != null) PluginNativeAction.read(directory, manifest, hook, event)
                }
            }
            directory.walkBottomUp().forEach { check(it.setWritable(false, false)) }
            if (localProvenance != null) {
                require(manifest.id == MIUI_RETENTION_ID && manifest.backend == "root" &&
                    manifest.runtime == "shell" && manifest.session == null)
                val current = requireNotNull(get(manifest.id))
                checkLocalMiuiPredecessor(current, localProvenance, localCodeOnly)
                directory.walkBottomUp().forEach(::syncLocalPath)
                syncLocalPath(objects)
                val candidate = InstalledPlugin(manifest, directory, current.stateDirectory, true,
                    approvalId = current.approvalId, refreshSuppressed = current.refreshSuppressed,
                    localProvenance = localProvenance)
                return requireNotNull(liveHandoff)(candidate) { published = true }
            }
            if (liveHandoff != null) {
                require(replace && !presentationOnly && expected != null && expectedInstallationId != null &&
                    verifiedPin != null && publication == null)
                val current = requireNotNull(get(manifest.id))
                check(current.installationId == expectedInstallationId)
                val candidate = InstalledPlugin(manifest, directory, current.stateDirectory, true, verifiedPin, current.approvalId, current.refreshSuppressed)
                // A persisted handoff owns the immutable object even if the caller loses its result.
                return liveHandoff(candidate) { published = true }
            }
            val publish = {
                synchronized(monitor) {
                    val previous = get(manifest.id)
                    check(expectedInstallationId == null || previous?.installationId == expectedInstallationId) {
                        "Installation changed since review. Reopen the catalog entry."
                    }
                    check(previous == null || replace && (!previous.enabled || presentationOnly)) {
                        "Explicit replacement of a disabled plugin required"
                    }
                    val state = previous?.stateDirectory ?: File(states, UUID.randomUUID().toString())
                    if (presentationOnly) check(state.isDirectory) { "Saved plugin state is unavailable." }
                    else check(state.mkdirs() || state.isDirectory)
                    val candidate = InstalledPlugin(manifest, directory, state, false, verifiedPin, refreshSuppressed = previous?.refreshSuppressed == true)
                    val replacement = if (presentationOnly) {
                        val current = requireNotNull(previous)
                        checkEnabledPresentationTarget(current, packageChangesOnly)
                        checkReplacementPublisher(current, requireNotNull(verifiedPin))
                        requirePresentationOnlyUpdate(current, candidate, packageChangesOnly)
                        candidate.copy(enabled = true, approvalId = current.approvalId)
                    } else if (previous != null && expectedInstallationId != null &&
                        expected != null && publication != null && sharesRootApproval(previous, candidate)) {
                        candidate.copy(approvalId = previous.approvalId)
                    } else candidate
                    try {
                        beforePublication?.invoke()
                        publicationStarted = true
                        publishPointer(replacement)
                        published = true
                    } finally { if (!published && previous == null) erase(state) }
                    previous?.let { erase(it.directory) }
                    replacement
                }
            }
            // A runtime-owned replacement publisher takes runtime lock -> claim -> store monitor.
            // Downloading, unpacking and package verification have all finished before this point.
            return if (controlAuthorization != null) {
                controlAuthorization { claimRun(manifest.id).use { publish() } } ?: throw PluginInstallCancelled()
            } else if (publication != null) publication(publish) else claimRun(manifest.id).use { publish() }
        } catch (error: Exception) {
            // Once pointer publication is entered, a lost outcome stays uncertain.
            if (controlAuthorization != null && !publicationStarted && error !is PluginInstallCancelled)
                throw PluginInstallRejected(error)
            throw error
        } finally {
            archive?.delete()
            if (!published && localProvenance != null) synchronized(monitor) {
                // Never erase an object referenced by the active pointer after a lost callback result.
                val pointer = File(index, MIUI_RETENTION_ID)
                published = runCatching {
                    pointer.bufferedReader().use { it.readLine() == directory.name }
                }.getOrElse { !Files.notExists(pointer.toPath(), NOFOLLOW_LINKS) }
            }
            if (!published) erase(directory)
        }
    }

    // The optional fifth pointer line belongs to this code-only handoff and its shared state.
    // Normal publication omits it, including a later replacement with the same approval.
    internal fun repairOrigin(plugin: InstalledPlugin, boot: Int): RepairDisable? = synchronized(monitor) {
        val lines = File(index, plugin.manifest.id).readLines()
        if (lines.firstOrNull() != plugin.installationId || lines.getOrNull(1) != plugin.stateDirectory.name)
            return@synchronized null
        lines.getOrNull(4)?.let { raw ->
            val origin = JSONObject(raw)
            RepairDisable(origin.getString("key"), origin.getString("generation"), origin.getInt("boot"))
                .takeIf { it.boot == boot }
        }
    }

    private fun publishPointer(plugin: InstalledPlugin, repair: RepairDisable? = null) {
        val pointer = File.createTempFile(".pointer", null, index)
        try {
            val contents = buildString {
                appendLine(plugin.installationId)
                appendLine(plugin.stateDirectory.name)
                val local = plugin.localProvenance
                if (local != null) {
                    require(plugin.sourcePin == null && repair == null)
                    appendLine(JSONObject().put("localMiui", local.toJson()))
                } else plugin.sourcePin?.let { appendLine(it.toJson()) }
                if (plugin.approvalId != plugin.installationId || repair != null || local != null) appendLine(plugin.approvalId)
                if (repair != null) appendLine(JSONObject().put("key", repair.key)
                    .put("generation", repair.generation).put("boot", repair.boot))
            }
            if (plugin.localProvenance == null) pointer.writeText(contents)
            else FileOutputStream(pointer).use { output ->
                output.write(contents.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(pointer.toPath(), File(index, plugin.manifest.id).toPath(), ATOMIC_MOVE)
            if (plugin.localProvenance != null) syncLocalIndex(index)
        } finally { pointer.delete() }
    }


    /** Resolve only the two immutable Store objects recorded before the configure dispatch. */
    internal fun liveObjects(update: LivePluginUpdate): Pair<InstalledPlugin, InstalledPlugin> = synchronized(monitor) {
        val current = requireNotNull(get(update.id))
        check(current.enabled && current.stateDirectory.name == update.state && current.stateDirectory.isDirectory &&
            current.approvalId == update.approval) { "Active plugin state or approval changed." }
        val pin = when (current.installationId) {
            update.before -> update.oldPin
            update.after -> update.newPin
            else -> error("Update belongs to a different installation.")
        }
        check(current.sourcePin == pin) { "Installed package pin changed." }
        fun installed(generation: String, source: GithubReleasePin): InstalledPlugin {
            require(UUID.fromString(generation).toString() == generation)
            val dir = File(objects, generation)
            return current.copy(directory = dir, manifest = PluginManifest.parse(File(dir, "plugin.json").readText()), sourcePin = source)
        }
        val old = installed(update.before, update.oldPin)
        val next = installed(update.after, update.newPin)
        check(old.manifest.id == update.id) { "Stored package identity changed." }
        requireLiveUpdate(old, next)
        old to next
    }

    internal fun commitLive(update: LivePluginUpdate): InstalledPlugin = synchronized(monitor) {
        val (_, next) = liveObjects(update)
        if (get(update.id)?.installationId != next.installationId) publishPointer(next)
        next
    }

    /** Publish only code after inspection of a stopped, compatible controller. Keep its old object for recovery. */
    internal fun publishRepairPackage(update: LivePluginUpdate, proof: PluginOutput, failed: RepairDisable,
                                      recordInspection: () -> Unit): InstalledPlugin = synchronized(monitor) {
        val (old, next) = liveObjects(update)
        check(get(update.id)?.installationId == update.before) { "Recovery handoff predecessor changed." }
        requireRepairHandoff(old, next)
        check(proof.code == 0 && proof.text == "REPAIRABLE ${update.token}\n") {
            "The reviewed package could not verify the interrupted controller state."
        }
        check(failed.generation == old.installationId || repairOrigin(old, failed.boot) == failed) {
            "Failed Disable belongs to a different recovery lineage."
        }
        recordInspection()
        publishPointer(next, failed)
        next
    }

    internal fun retireLiveObject(id: String, directory: File) = synchronized(monitor) {
        check(directory.parentFile == objects)
        if (get(id)?.directory != directory) erase(directory)
    }

    private fun unpack(archive: File, directory: File) {
        val count = checkCentralDirectory(archive)
        ZipFile(archive).use { zip ->
            require(zip.size() == count)
            val seen = mutableSetOf<String>()
            var remaining = ARCHIVE_LIMIT
            for (entry in zip.entries()) {
                val path = PluginManifest.path(entry.name.removeSuffix("/"))
                require(seen.add(path)) { "Duplicate archive path" }
                val file = File(directory, path)
                if (entry.isDirectory) {
                    require(entry.size == 0L && (file.mkdirs() || file.isDirectory))
                    continue
                }
                require(entry.size in 0..remaining && (path != "plugin.json" || entry.size <= 65536))
                file.parentFile!!.let { require(it.mkdirs() || it.isDirectory) }
                require(file.createNewFile())
                val crc = CRC32()
                zip.getInputStream(entry).use { input ->
                    file.outputStream().use { out ->
                        val size = boundedCopy(input, java.util.zip.CheckedOutputStream(out, crc), entry.size)
                        require(size == entry.size && crc.value == entry.crc) { "Damaged archive entry" }
                        remaining -= size
                    }
                }
            }
        }
    }

    companion object {
        private val monitor = Any()
        private val claims = mutableSetOf<File>()
        internal const val ARCHIVE_LIMIT = 128L * 1024 * 1024
        internal fun boundedCopy(input: InputStream, output: java.io.OutputStream, limit: Long): Long {
            var size = 0L
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return size
                size += n
                require(size <= limit) { "Size limit exceeded" }
                output.write(buffer, 0, n)
            }
        }

        // ZipFile does not expose Unix file type bits. Inspect the same central directory before extraction.
        private fun checkCentralDirectory(archive: File): Int = RandomAccessFile(archive, "r").use { f ->
            fun u16() = java.lang.Short.reverseBytes(f.readShort()).toInt() and 65535
            fun u32() = Integer.reverseBytes(f.readInt()).toLong() and 0xffffffffL
            val end = f.length() - 22
            var offset = end
            while (true) {
                require(offset >= 0 && end - offset <= 65535) { "Invalid ZIP end record" }
                f.seek(offset)
                if (u32() == 0x06054b50L) {
                    f.seek(offset + 20)
                    if (u16().toLong() == end - offset) break
                }
                offset--
            }
            f.seek(offset + 4)
            require(u16() == 0 && u16() == 0)
            val count = u16()
            require(u16() == count && count in 1..512)
            val length = u32()
            val start = u32()
            require(start + length == offset)
            f.seek(start)
            repeat(count) {
                val header = f.filePointer
                require(u32() == 0x02014b50L)
                f.seek(header + 28)
                val skip = u16() + u16() + u16()
                f.seek(header + 38)
                val type = (u32() ushr 28).toInt()
                require(type in setOf(0, 4, 8)) { "Links and special files are unsupported" }
                f.seek(header + 46 + skip)
            }
            require(f.filePointer == offset)
            count
        }

        private fun erase(file: File) {
            if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) {
                file.setWritable(true, true)
                file.listFiles()?.forEach(::erase)
            }
            file.delete()
        }
    }
}

internal fun checkEnabledPresentationTarget(plugin: InstalledPlugin, packageChangesOnly: Boolean = false) {
    check(plugin.enabled) { "Enabled state changed since review. Reopen the catalog entry." }
    check(plugin.manifest.runtime == "shell" && plugin.manifest.session == null) {
        "Only sessionless shell plugins support an enabled presentation update."
    }
    if (packageChangesOnly) {
        check(plugin.requestedOn) { "Resolve the stopped controller before changing package refresh." }
        check(plugin.sourcePin != null && plugin.manifest.hooks.run != null && plugin.manifest.triggers.intervalMinutes != null) {
            "Package-change metadata requires a verified installation with an interval and a Run hook."
        }
    } else {
        // Scheduled requests target the old installation generation.
        check(plugin.manifest.triggers == PluginTriggers(false, null, false)) {
            "Disable automatically triggered plugins before replacing them."
        }
    }
}

internal fun checkReplacementPublisher(current: InstalledPlugin, candidate: GithubReleasePin) {
    val previous = current.sourcePin ?: return
    require(previous.repository == candidate.repository && previous.manifestPath == candidate.manifestPath) {
        "The verified plugin source changed."
    }
}

// Approval selects a user preference. Receipts and session owners always use installationId.
internal fun sharesRootApproval(previous: InstalledPlugin, replacement: InstalledPlugin): Boolean {
    val old = previous.manifest
    val next = replacement.manifest
    val publisher = previous.sourcePin ?: return false
    val source = replacement.sourcePin ?: return false
    return old.id == next.id && previous.stateDirectory == replacement.stateDirectory &&
        publisher.repository == source.repository && publisher.manifestPath == source.manifestPath &&
        old.backend == "root" && next.backend == "root" &&
        (old.runtime == next.runtime || old.runtime == "shell" && next.runtime == "binary") &&
        (old.hooks.enable != null) == (next.hooks.enable != null) &&
        (old.hooks.run != null) == (next.hooks.run != null) &&
        (old.hooks.disable != null) == (next.hooks.disable != null) &&
        old.triggers == next.triggers && old.session?.protocol == next.session?.protocol &&
        old.quickSettings == next.quickSettings
}
