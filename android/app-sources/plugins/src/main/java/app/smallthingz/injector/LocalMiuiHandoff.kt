package app.smallthingz.injector

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

internal const val LOCAL_MIUI_ZIP_SHA256 = "9e73a4f2e4fbd844d969857250be793fb4777717bcbfe25e56fed86882982657"
internal const val LOCAL_MIUI_SOURCE_COMMIT = "d4d5822515d19703e1056600ee7f0ae8745d3e9c"
internal const val BUDGET_MIUI_ZIP_SHA256 = "466d16f21ba79544ff882b7352520ee486720e2d2b62ed62735dbf8467bf5ec9"

/** Exact reviewed artifacts, including historical bytes needed for receipt recovery. */
internal data class ReviewedLocalMiuiPackage(
    val sha256: String, val sourceCommit: String, val predecessorSha256: String,
    val size: Int, val hookSha256: String, val payloadDigest: String,
)

internal val REVIEWED_LOCAL_MIUI_PACKAGES = listOf(
    ReviewedLocalMiuiPackage(LOCAL_MIUI_ZIP_SHA256, LOCAL_MIUI_SOURCE_COMMIT, MIUI_INVENTORY_PACKAGE,
        30_650, MIUI_INVENTORY_HOOK, LOCAL_MIUI_PAYLOAD_DIGEST),
    ReviewedLocalMiuiPackage(BUDGET_MIUI_ZIP_SHA256, "c4af579e80fc957901762488d59c488c174fd52f", LOCAL_MIUI_ZIP_SHA256,
        31_891, "b39697eb0b1a001e46b1f5f0936243faf6221006c9a347e71d287c631a2ee5b6",
        "f8b2595be53639b4d94e35f19334329f29292005f4c4373533a550c917a5ea7f"),
)

/** Exact code-only successor; never fall back to the active/historical handoff list. */
internal val REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES = listOf(
    ReviewedLocalMiuiPackage("14fec4f61e3a2d01131491e05cd695b1820635896c9a639196dcd389f7e8d5d6",
        "5a6321b9e3418e767f35e00cd0b3e2936a772de7", BUDGET_MIUI_ZIP_SHA256, 47_210,
        "02d174686b858ab1cca2f334a557301cd9436882391dbed3ad85e743f299a519",
        "a9bfee8376107b71d129a0db6d3ef2c0d9888bc6c9604fb75085de0a86b3c10c"),
)

/** Observed file identity only: this response conveys neither execution admission nor worker termination. */
internal data class LocalMiuiPendingEnableJournal(val journalSha256: String, val migrationSha256: String,
                                                val field: String) {
    companion object {
        fun parse(line: String, token: String, boot: String, generation: String): LocalMiuiPendingEnableJournal {
            listOf(token, boot, generation).forEach(::localMiuiCanonicalUuid)
            require(line.endsWith("\n") && line.count { it == '\n' } == 1 && '\r' !in line)
            val fields = line.dropLast(1).split(' ')
            require(fields.size == 8 && fields.take(4) ==
                listOf("PENDING_ENABLE_JOURNAL1", token, boot, generation) && fields[6] == "ENABLE")
            require(fields[4].matches(LOCAL_MIUI_DIGEST) && fields[5].matches(LOCAL_MIUI_DIGEST))
            require(fields[7] in setOf("hide_self", "show_hidden"))
            return LocalMiuiPendingEnableJournal(fields[4], fields[5], fields[7])
        }
    }
}

/** Durable transaction identity, separate from each fresh UI attempt's receipt key.
 * This is data, not admission. The caller must freshly check approval, custody and the exact artifact.
 * The original receipt digest includes its raw log/revision/status; no receipt is rewritten here. */
internal data class LocalMiuiOrderedEnableBinding(
    val generation: String,
    val state: String,
    val approval: String,
    val packageSha256: String,
    val boot: String,
    val predecessorGeneration: String,
    val predecessorKey: String,
    val predecessorReceiptSha256: String,
    val journalSha256: String,
    val migrationSha256: String,
) {
    val predecessorOperationId: String get() = UUID.nameUUIDFromBytes(
        "inject-miui-predecessor-v1\u0000$predecessorGeneration\u0000$predecessorKey".toByteArray(Charsets.UTF_8)).toString()
    init {
        listOf(generation, state, approval, boot, predecessorGeneration).forEach(::localMiuiCanonicalUuid)
        require(predecessorKey.length in 1..256 && predecessorKey.none(Char::isISOControl))
        listOf(packageSha256, predecessorReceiptSha256, journalSha256, migrationSha256).forEach {
            require(it.matches(LOCAL_MIUI_DIGEST))
        }
    }

    fun toJson(): JSONObject = JSONObject().put("generation", generation).put("state", state)
        .put("approval", approval).put("packageSha256", packageSha256).put("boot", boot)
        .put("predecessorGeneration", predecessorGeneration).put("predecessorKey", predecessorKey)
        .put("predecessorOperationId", predecessorOperationId)
        .put("predecessorReceiptSha256", predecessorReceiptSha256)
        .put("journalSha256", journalSha256).put("migrationSha256", migrationSha256)

    companion object {
        fun parse(json: JSONObject): LocalMiuiOrderedEnableBinding {
            require(json.keys().asSequence().toSet() == setOf("generation", "state", "approval", "packageSha256",
                "boot", "predecessorGeneration", "predecessorKey", "predecessorReceiptSha256",
                "journalSha256", "migrationSha256", "predecessorOperationId"))
            fun string(key: String) = json.get(key) as String
            return LocalMiuiOrderedEnableBinding(string("generation"), string("state"), string("approval"),
                string("packageSha256"), string("boot"), string("predecessorGeneration"), string("predecessorKey"),
                string("predecessorReceiptSha256"), string("journalSha256"), string("migrationSha256")).also {
                require(it.predecessorOperationId == string("predecessorOperationId"))
            }
        }
    }
}

internal data class LocalMiuiOrderedEnableReservation(val binding: LocalMiuiOrderedEnableBinding,
                                                     val transactionId: String) {
    init {
        localMiuiCanonicalUuid(transactionId)
        require(transactionId != binding.predecessorKey)
    }

    fun toJson(): JSONObject = JSONObject().put("binding", binding.toJson()).put("transactionId", transactionId)

    companion object {
        fun parse(json: JSONObject): LocalMiuiOrderedEnableReservation {
            require(json.keys().asSequence().toSet() == setOf("binding", "transactionId"))
            return LocalMiuiOrderedEnableReservation(LocalMiuiOrderedEnableBinding.parse(json.getJSONObject("binding")),
                json.get("transactionId") as String)
        }
    }
}

internal enum class LocalMiuiRetiredPhase { ORDINARY_EXACT_AFTERIMAGE, REPLAN }
internal data class LocalMiuiRetiredDisposition(val phase: LocalMiuiRetiredPhase, val liveSha256: String,
                                              val parentIntentSha256: String) {
    init { require(liveSha256.matches(LOCAL_MIUI_DIGEST) && parentIntentSha256.matches(LOCAL_MIUI_DIGEST)) }
}

internal data class LocalMiuiOrderedContinuation(val parentId: String, val child: LocalMiuiOrderedEnableReservation,
                                                val disposition: LocalMiuiRetiredDisposition) {
    init { localMiuiCanonicalUuid(parentId); require(parentId != child.transactionId) }
    fun toJson() = JSONObject().put("parentId", parentId).put("child", child.toJson())
        .put("phase", disposition.phase.name).put("liveSha256", disposition.liveSha256)
        .put("parentIntentSha256", disposition.parentIntentSha256)
    companion object {
        fun parse(json: JSONObject): LocalMiuiOrderedContinuation {
            require(json.keys().asSequence().toSet() == setOf("parentId", "child", "phase", "liveSha256", "parentIntentSha256"))
            return LocalMiuiOrderedContinuation(json.get("parentId") as String,
                LocalMiuiOrderedEnableReservation.parse(json.getJSONObject("child")),
                LocalMiuiRetiredDisposition(LocalMiuiRetiredPhase.valueOf(json.get("phase") as String),
                    json.get("liveSha256") as String, json.get("parentIntentSha256") as String))
        }
    }
}

private val LOCAL_MIUI_DIGEST = Regex("[0-9a-f]{64}")
private fun localMiuiCanonicalUuid(value: String) { require(UUID.fromString(value).toString() == value) }

internal fun localMiuiDigest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }

private fun localMiuiQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"
private val localMiuiOrderedNames = listOf("INJECTOR_ORDERED_PROTOCOL", "INJECTOR_ORDERED_REQUEST_ID",
    "INJECTOR_ORDERED_PREDECESSOR_ID", "INJECTOR_ORDERED_BOOT_ID", "INJECTOR_ORDERED_JOURNAL_SHA256",
    "INJECTOR_ORDERED_MIGRATION_SHA256", "INJECTOR_ORDERED_PERMIT", "INJECTOR_ORDERED_PERMIT_SHA256",
    "INJECTOR_ORDERED_PACKAGE_SHA256", "INJECTOR_ORDERED_PARENT_ID", "INJECTOR_ORDERED_PHASE",
    "INJECTOR_ORDERED_LIVE_SHA256", "INJECTOR_ORDERED_PARENT_INTENT_SHA256")

/** The narrow wrapper holds the existing staged-manifest FD8; the hook owns the state FD9. */
private fun localMiuiScriptPrefix(plugin: InstalledPlugin, pin: ReviewedLocalMiuiPackage): String {
    localMiuiCanonicalUuid(plugin.installationId); localMiuiCanonicalUuid(plugin.stateDirectory.name)
    require(plugin.manifest.id == MIUI_RETENTION_ID && plugin.manifest.backend == "root" &&
        plugin.manifest.runtime == "shell" && plugin.manifest.hooks.enable == "hook.sh" &&
        plugin.manifest.liveUpdate?.inspect == "hook.sh")
    require(pin.sha256 == plugin.localProvenance?.sha256 && pin.hookSha256.matches(LOCAL_MIUI_DIGEST) &&
        pin.payloadDigest.matches(LOCAL_MIUI_DIGEST))
    val home = "/data/local/injector-${plugin.stateDirectory.name}"
    return """
        set -eu
        umask 077
        [ "${'$'}(id -u)" = 0 ]
        cd "$home/${plugin.installationId}"
        exec 8<plugin.json
        flock -n 8 8<&8
        printf '%s\n' '${pin.hookSha256}  hook.sh' '${pin.payloadDigest}  payload.sha256' | sha256sum -c - >/dev/null
        sha256sum -c payload.sha256 >/dev/null
        unset INJECTOR_UPDATE_ID INJECTOR_REFRESH_CHALLENGE INJECTOR_RECOVERY_HANDOFF INJECTOR_CODE_ONLY_PENDING_ENABLE INJECTOR_EXPLICIT_ENABLE_ID INJECTOR_EXPLICIT_ENABLE_GENERATION ${localMiuiOrderedNames.joinToString(" ")}
        export INJECTOR_PLUGIN_DIR="$home/${plugin.installationId}" INJECTOR_STATE_DIR="$home/state" PLUGIN_STATE_DIR="$home/state"
    """.trimIndent()
}

internal fun localMiuiPassiveScript(plugin: InstalledPlugin, pin: ReviewedLocalMiuiPackage, challenge: String): String {
    localMiuiCanonicalUuid(challenge)
    return localMiuiScriptPrefix(plugin, pin) + "\n" + """
        export INJECTOR_EVENT=inspect-update INJECTOR_UPDATE_ID=$challenge INJECTOR_CODE_ONLY_PENDING_ENABLE=1
        exec /system/bin/sh ./hook.sh 8<&8
    """.trimIndent()
}

internal fun localMiuiOrderedPermit(record: LocalMiuiOrderedEnableReservation, attempt: String,
                                   continuation: LocalMiuiOrderedContinuation? = null): ByteArray {
    localMiuiCanonicalUuid(attempt)
    require(attempt != record.transactionId && attempt != record.binding.predecessorOperationId)
    val b = record.binding
    require(continuation == null || continuation.child == record)
    val fields = listOf(if (continuation == null) "MIUI_ORDERED_PERMIT1" else "MIUI_ORDERED_CONTINUE_PERMIT1", attempt, b.generation, b.state, b.boot,
        b.predecessorOperationId, record.transactionId, b.journalSha256, b.migrationSha256, b.packageSha256)
    val phase = continuation?.let { listOf(it.parentId, it.disposition.phase.name,
        it.disposition.liveSha256, it.disposition.parentIntentSha256) }.orEmpty()
    return (fields + phase).joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)
}

internal fun localMiuiOrderedScript(plugin: InstalledPlugin, pin: ReviewedLocalMiuiPackage,
                                   record: LocalMiuiOrderedEnableReservation, attempt: String,
                                   permit: java.io.File, continuation: LocalMiuiOrderedContinuation? = null,
                                   inspectRetired: Boolean = false): String {
    require(!inspectRetired || continuation == null)
    val bytes = localMiuiOrderedPermit(record, attempt, continuation)
    require(permit.canonicalFile == permit.absoluteFile && permit.name == "miui-ordered-$attempt.permit")
    val b = record.binding
    require(b.generation == plugin.installationId && b.state == plugin.stateDirectory.name && b.packageSha256 == pin.sha256)
    val protocol = if (inspectRetired) "ORDERED_INSPECT_RETIRED1" else if (continuation != null) "ORDERED_CONTINUE1" else "ORDERED_ENABLE1"
    val phaseEnvironment = continuation?.let { """
        export INJECTOR_ORDERED_PARENT_ID=${it.parentId} INJECTOR_ORDERED_PHASE=${it.disposition.phase.name}
        export INJECTOR_ORDERED_LIVE_SHA256=${it.disposition.liveSha256} INJECTOR_ORDERED_PARENT_INTENT_SHA256=${it.disposition.parentIntentSha256}
    """.trimIndent() }.orEmpty()
    return localMiuiScriptPrefix(plugin, pin) + "\n" + """
        [ -f ${localMiuiQuote(permit.absolutePath)} ] && [ ! -L ${localMiuiQuote(permit.absolutePath)} ]
        printf '%s\n' ${localMiuiQuote("${localMiuiDigest(bytes)}  ${permit.absolutePath}")} | sha256sum -c - >/dev/null
        export INJECTOR_EVENT=enable INJECTOR_EXPLICIT_ENABLE_ID=$attempt INJECTOR_EXPLICIT_ENABLE_GENERATION=${b.generation}
        export INJECTOR_ORDERED_PROTOCOL=$protocol INJECTOR_ORDERED_REQUEST_ID=${record.transactionId}
        export INJECTOR_ORDERED_PREDECESSOR_ID=${b.predecessorOperationId} INJECTOR_ORDERED_BOOT_ID=${b.boot}
        export INJECTOR_ORDERED_JOURNAL_SHA256=${b.journalSha256} INJECTOR_ORDERED_MIGRATION_SHA256=${b.migrationSha256}
        export INJECTOR_ORDERED_PACKAGE_SHA256=${b.packageSha256}
        export INJECTOR_ORDERED_PERMIT=${localMiuiQuote(permit.absolutePath)} INJECTOR_ORDERED_PERMIT_SHA256=${localMiuiDigest(bytes)}
        $phaseEnvironment
        exec /system/bin/sh ./hook.sh 8<&8
    """.trimIndent()
}

/** Reuse the existing bounded EOF/exit collector, with authorization around start only.
 * Ordered diagnostics use a separate file; no diagnostic stripping can manufacture a protocol line. */
internal fun localMiuiCollectEof(builder: ProcessBuilder, stderr: java.io.File? = null,
                                start: (ProcessBuilder) -> Process): PluginOutput {
    if (android.os.Build.VERSION.SDK_INT < 30) {
        throw UnsupportedOperationException("Nonblocking output collection requires Android API 30.")
    }
    val pipe = android.os.ParcelFileDescriptor.createPipe()
    try {
        val readFd = pipe[0].fileDescriptor
        val flags = android.system.Os.fcntlInt(readFd, android.system.OsConstants.F_GETFL, 0)
        android.system.Os.fcntlInt(readFd, android.system.OsConstants.F_SETFL, flags or android.system.OsConstants.O_NONBLOCK)
        val poll = android.system.StructPollfd().apply {
            fd = readFd; events = android.system.OsConstants.POLLIN.toShort()
        }
        builder.redirectErrorStream(stderr == null)
        if (stderr != null) builder.redirectError(stderr)
        builder.redirectOutput(java.io.File("/proc/self/fd/${pipe[1].fd}"))
        val child = start(builder)
        return PluginProcess.collectInventory(child, pipe[1]::close, label = "MIUI code repair") { buffer, timeout ->
            try {
                check(android.system.Os.poll(arrayOf(poll), timeout) > 0) { "MIUI code repair output timed out." }
                android.system.Os.read(readFd, buffer, 0, buffer.size)
            } catch (error: android.system.ErrnoException) {
                if (error.errno == android.system.OsConstants.EINTR || error.errno == android.system.OsConstants.EAGAIN) null else throw error
            }
        }
    } finally { pipe.forEach { runCatching { it.close() } } }
}

/** Test seam for the exact local code-repair route; production always uses the existing root/EOF collector. */
internal interface LocalMiuiCodeRepairIo {
    fun rootReady(): Boolean
    fun collect(builder: ProcessBuilder, stderr: java.io.File?, start: (ProcessBuilder) -> Process): PluginOutput
    /** Injected fixture transport only; production has no instance of this interface. */
    fun ordinaryHook(plugin: InstalledPlugin, hook: String, event: String, requestKey: String): PluginOutput =
        error("Unexpected ordinary hook in the local code-repair fixture: $event")
}

internal data class LocalMiuiCodeOnlyEvidence(val state: String, val approval: String, val predecessorKey: String,
                                           val receiptSha256: String, val migrationSha256: String) {
    init {
        listOf(state, approval).forEach(::localMiuiCanonicalUuid)
        require(predecessorKey.length in 1..256 && predecessorKey.none(Char::isISOControl))
        require(receiptSha256.matches(LOCAL_MIUI_DIGEST) && migrationSha256.matches(LOCAL_MIUI_DIGEST))
    }
    fun toJson() = JSONObject().put("state", state).put("approval", approval).put("predecessorKey", predecessorKey)
        .put("receiptSha256", receiptSha256).put("migrationSha256", migrationSha256)
    companion object {
        fun parse(json: JSONObject): LocalMiuiCodeOnlyEvidence {
            require(json.keys().asSequence().toSet() == setOf("state", "approval", "predecessorKey", "receiptSha256", "migrationSha256"))
            return LocalMiuiCodeOnlyEvidence(json.get("state") as String, json.get("approval") as String,
                json.get("predecessorKey") as String, json.get("receiptSha256") as String, json.get("migrationSha256") as String)
        }
        fun schema() = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("required", org.json.JSONArray(listOf("state", "approval", "predecessorKey", "receiptSha256", "migrationSha256")))
            .put("properties", JSONObject().apply {
                listOf("state", "approval", "predecessorKey", "receiptSha256", "migrationSha256").forEach {
                    put(it, JSONObject().put("type", "string"))
                }
            })
    }
}

internal data class LocalMiuiCodePublication(val oldProvenance: LocalPackageProvenance,
                                           val provenance: LocalPackageProvenance,
                                           val binding: LocalMiuiOrderedEnableBinding) {
    val evidence get() = LocalMiuiCodeOnlyEvidence(binding.state, binding.approval, binding.predecessorKey,
        binding.predecessorReceiptSha256, binding.migrationSha256)
    init {
        require(oldProvenance.sha256 == BUDGET_MIUI_ZIP_SHA256 && provenance.predecessorSha256 == oldProvenance.sha256)
        require(provenance.predecessorGeneration == binding.predecessorGeneration &&
            provenance.sha256 == binding.packageSha256 && provenance.bootId == binding.boot &&
            provenance.journalSha256 == binding.journalSha256 && binding.generation != binding.predecessorGeneration)
    }
    fun toJson() = JSONObject().put("oldProvenance", oldProvenance.toJson())
        .put("provenance", provenance.toJson()).put("binding", binding.toJson())
    companion object {
        fun parse(json: JSONObject): LocalMiuiCodePublication {
            require(json.keys().asSequence().toSet() == setOf("oldProvenance", "provenance", "binding"))
            return LocalMiuiCodePublication(LocalPackageProvenance.parse(json.getJSONObject("oldProvenance")),
                LocalPackageProvenance.parse(json.getJSONObject("provenance")),
                LocalMiuiOrderedEnableBinding.parse(json.getJSONObject("binding")))
        }
    }
}

internal fun reviewedLocalMiuiPackage(sha256: String): ReviewedLocalMiuiPackage? =
    (REVIEWED_LOCAL_MIUI_PACKAGES + REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES).singleOrNull { it.sha256 == sha256 }

internal fun LocalPackageProvenance.reviewedPackage(): ReviewedLocalMiuiPackage? =
    reviewedLocalMiuiPackage(sha256)?.takeIf {
        it.sourceCommit == sourceCommit && it.predecessorSha256 == predecessorSha256
    }

internal fun InstalledPlugin.matchesLocalMiuiPredecessor(sha256: String): Boolean =
    manifest.id == MIUI_RETENTION_ID && if (sourcePin != null) localProvenance == null && sourcePin.sha256 == sha256 &&
        sourcePin.repository.equals(PluginCatalog.DEFAULT_CATALOG.url, ignoreCase = true) &&
        sourcePin.manifestPath == "plugins/$MIUI_RETENTION_ID/plugin.json"
    else isReviewedLocalMiui() && localProvenance?.sha256 == sha256

internal class LocalMiuiHandoff(
    val installationId: String,
    val predecessorSha256: String,
    val sha256: String,
    val sourceCommit: String,
    val bootId: String,
    val journalSha256: String,
    val bytes: ByteArray,
    val pendingRecovery: LocalMiuiPendingRecovery? = null,
    val codeOnly: LocalMiuiCodeOnlyEvidence? = null,
) {
    fun fingerprint(): String = listOf(installationId, predecessorSha256, sha256, sourceCommit, bootId, journalSha256)
        .joinToString("\u0000") + (pendingRecovery?.let { "\u0000pending-recovery\u0000" + it.fingerprint() } ?: "") +
        (codeOnly?.let { "\u0000code-only-pending-enable\u0000${it.state}\u0000${it.approval}\u0000${it.predecessorKey}\u0000${it.receiptSha256}\u0000${it.migrationSha256}" } ?: "")

    companion object {
        fun parse(args: JSONObject, readStaged: ((String) -> ByteArray)? = null): LocalMiuiHandoff =
            parse(args, readStaged, REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES)

        fun parse(args: JSONObject, readStaged: ((String) -> ByteArray)?,
                  codeOnlyPackages: List<ReviewedLocalMiuiPackage>): LocalMiuiHandoff {
            fun string(name: String) = requireNotNull(args.opt(name) as? String)
            fun uuid(name: String) = string(name).also { require(UUID.fromString(it).toString() == it) }
            require(string("plugin_id") == MIUI_RETENTION_ID)
            val generation = uuid("installation_id")
            val boot = uuid("boot_id")
            val journal = string("journal_sha256").also { require(it.matches(Regex("[0-9a-f]{64}"))) }
            val codeOnly = if (args.has("code_only_pending_enable"))
                LocalMiuiCodeOnlyEvidence.parse(args.getJSONObject("code_only_pending_enable")) else null
            require(codeOnly == null || !args.has("pending_recovery"))
            val reviewed = requireNotNull((if (codeOnly == null) REVIEWED_LOCAL_MIUI_PACKAGES else codeOnlyPackages)
                .singleOrNull { it.sha256 == string("sha256") })
            require(codeOnly == null || reviewed.predecessorSha256 == BUDGET_MIUI_ZIP_SHA256)
            require(string("predecessor_sha256") == reviewed.predecessorSha256 &&
                string("source_commit") == reviewed.sourceCommit)
            // The historical pending handoff protocol is not generalized to new predecessors.
            require(!args.has("pending_recovery") || reviewed.sha256 == LOCAL_MIUI_ZIP_SHA256)
            require(args.has("zip_base64") != args.has("zip_source")) { "Choose one reviewed ZIP source." }
            val bytes = if (args.has("zip_source")) {
                require(string("zip_source") == "reviewed_stage")
                requireNotNull(readStaged) { "Reviewed ZIP staging is unavailable." }.invoke(reviewed.sha256)
            } else Base64.getDecoder().decode(string("zip_base64"))
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            require(bytes.size == reviewed.size && digest == reviewed.sha256)
            return LocalMiuiHandoff(generation, reviewed.predecessorSha256, digest, reviewed.sourceCommit,
                boot, journal, bytes, if (args.has("pending_recovery"))
                    LocalMiuiPendingRecovery.parse(args.getJSONObject("pending_recovery")) else null, codeOnly)
        }
    }
}

/** Read-only receipt checks omit repair. A managed repair runs under the installation claim. */
internal fun confirmLocalMiuiSchedule(plugin: InstalledPlugin, key: String, hasInterval: () -> Boolean,
                                      repair: (() -> Unit)?): InstalledPlugin? {
    if (!plugin.requestedOn || !plugin.isReviewedLocalMiui() || plugin.localProvenance?.requestKey != key) return null
    if (hasInterval()) return plugin
    if (repair == null) return null
    repair()
    return plugin.takeIf { hasInterval() }
}
