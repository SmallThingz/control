package app.smallthingz.injector

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import rikka.shizuku.Shizuku
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

internal class PluginUnknown(message: String, val partial: ByteArray = byteArrayOf()) : Exception(message)
internal data class PluginOutput(val code: Int, val bytes: ByteArray) {
    val text: String get() = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
        .replaceWith("?").decode(java.nio.ByteBuffer.wrap(bytes)).toString()
}

internal enum class SessionInspection {
    ACTIVE, RESTORED, EXTERNALLY_CHANGED, UNREADABLE;

    fun reconcile(hasLiveOwner: Boolean, recordRestoration: () -> Unit): Boolean = when (this) {
        ACTIVE -> {
            if (!hasLiveOwner) throw SessionStillActive()
            true
        }
        RESTORED -> {
            check(!hasLiveOwner) { "The controller has restored and the session is ending." }
            recordRestoration()
            false
        }
        EXTERNALLY_CHANGED -> throw PluginUnknown("The controller or its value changed externally.")
        UNREADABLE -> throw PluginUnknown("The recorded controller state could not be verified.")
    }

    companion object {
        fun read(output: PluginOutput, nonce: String): SessionInspection =
            entries.singleOrNull { output.code == 0 && output.text == "INSPECTED $nonce ${it.name}\n" } ?: UNREADABLE
    }
}

internal class SessionStillActive : IllegalStateException("The previous controller is still active. Wait for its lease to end.")

internal object PluginProcess {
    private val nullFile = File("/dev/null")
    private const val EXPLICIT_ENABLE_ID = "INJECTOR_EXPLICIT_ENABLE_ID"
    private const val EXPLICIT_ENABLE_GENERATION = "INJECTOR_EXPLICIT_ENABLE_GENERATION"
    private const val CLEAR_EXPLICIT_ENABLE = "unset $EXPLICIT_ENABLE_ID $EXPLICIT_ENABLE_GENERATION"

    fun archive(directory: File, target: File) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            for (file in directory.walkTopDown().drop(1)) {
                require(file.canonicalFile == file.absoluteFile) { "Linked plugin content" }
                val path = PluginManifest.path(file.relativeTo(directory).invariantSeparatorsPath)
                zip.putNextEntry(ZipEntry(if (file.isDirectory) "$path/" else path))
                if (file.isFile) file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun app(directory: File, state: File, hook: String, runtime: String, event: String, inputs: String = "{}"): PluginOutput {
        require(runtime == "shell") { "Android does not support executing downloaded binaries under the app backend" }
        val builder = ProcessBuilder("/system/bin/sh", File(directory, PluginManifest.path(hook)).absolutePath)
            .directory(directory)
        builder.environment().apply {
            remove(EXPLICIT_ENABLE_ID)
            remove(EXPLICIT_ENABLE_GENERATION)
            remove(MIUI_REFRESH_CHALLENGE)
            put("INJECTOR_PLUGIN_DIR", directory.absolutePath)
            put("INJECTOR_STATE_DIR", state.absolutePath)
            put("PLUGIN_STATE_DIR", state.absolutePath)
            put("INJECTOR_EVENT", event)
            putAll(inputEnvironment(inputs))
        }
        return finish(builder.redirectInput(nullFile))
    }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    private fun hookCommand(hook: String, runtime: String, inspect: Boolean = false): String {
        require(runtime in setOf("shell", "binary"))
        val path = quote("./" + PluginManifest.path(hook))
        return when {
            runtime == "shell" -> "exec /system/bin/sh $path"
            inspect -> "exec $path"
            else -> "chmod 700 $path && exec $path"
        }
    }

    fun staged(input: File, installation: String, token: String, hook: String, runtime: String,
               event: String, su: Boolean, inputs: String = "{}", permit: File? = null,
               lockStaged: Boolean = permit != null, explicitEnableId: String? = null, refreshChallenge: String? = null, localMiuiPackage: ReviewedLocalMiuiPackage? = null): PluginOutput {
        val script = stageScript(installation, token, hook, runtime, event, su, inputs, permit, lockStaged, explicitEnableId, refreshChallenge, localMiuiPackage)
        val builder = if (su) ProcessBuilder("su", "-c", script) else ProcessBuilder("/system/bin/sh", "-c", script)
        builder.redirectInput(input)
        if (refreshChallenge != null) return finishWithEof(builder, "MIUI refresh")
        return try { finish(builder) } catch (e: java.io.IOException) {
            if (!lockStaged) throw e
            throw PluginUnknown("Controller process completion was not recorded.")
        }
    }

    internal fun stageScript(installation: String, token: String, hook: String, runtime: String,
                             event: String, su: Boolean, inputs: String = "{}", permit: File? = null,
                             lockStaged: Boolean = permit != null, explicitEnableId: String? = null, refreshChallenge: String? = null, localMiuiPackage: ReviewedLocalMiuiPackage? = null): String {
        UUID.fromString(installation)
        UUID.fromString(token)
        require(permit == null || lockStaged)
        val enableEnvironment = if (explicitEnableId == null) CLEAR_EXPLICIT_ENABLE else {
            require(su && runtime == "shell" && event == "enable")
            require(UUID.fromString(explicitEnableId).toString() == explicitEnableId)
            require(UUID.fromString(installation).toString() == installation)
            "export $EXPLICIT_ENABLE_ID=${quote(explicitEnableId)} $EXPLICIT_ENABLE_GENERATION=${quote(installation)}"
        }
        val refreshEnvironment = if (refreshChallenge == null) "unset $MIUI_REFRESH_CHALLENGE" else {
            require(su && runtime == "shell" && event == "interval" && hook == "hook.sh")
            require(UUID.fromString(refreshChallenge).toString() == refreshChallenge)
            require(localMiuiPackage == null || localMiuiPackage == reviewedLocalMiuiPackage(localMiuiPackage.sha256))
            val hookDigest = localMiuiPackage?.hookSha256 ?: MIUI_INVENTORY_HOOK
            val payloadDigest = localMiuiPackage?.payloadDigest ?: MIUI_INVENTORY_PAYLOAD_DIGEST
            """printf '%s\n' '$hookDigest  hook.sh' '$payloadDigest  payload.sha256' | sha256sum -c - >/dev/null
                |export $MIUI_REFRESH_CHALLENGE=${quote(refreshChallenge)}
                |IFS= read -r refresh_boot < /proc/sys/kernel/random/boot_id
                |printf 'INJECTOR_REFRESH_BOOT %s %s\n' "${'$'}$MIUI_REFRESH_CHALLENGE" "${'$'}refresh_boot"
            """.trimMargin().trimEnd()
        }
        val command = if (!lockStaged) hookCommand(hook, runtime) else {
            require(su && runtime == "binary" && permit != null)
            val path = quote("./" + PluginManifest.path(hook))
            val admission = "[ -f ${quote(permit.absolutePath)} ] || exit 1"
            "${stagedManifestLock()}\n$admission\nchmod 700 $path\nexec $path 8<&8"
        }
        return """
            set -eu
            umask 077
            uid=${'$'}(id -u)
            ${if (su) "[ \"\$uid\" = 0 ] || exit 126" else ":"}
            if [ "${'$'}uid" = 0 ]; then base=/data/local; else base=/data/local/tmp; fi
            home=${'$'}base/injector-$token
            mkdir -p "${'$'}home/state"
            dir=${'$'}home/$installation
            if [ ! -d "${'$'}dir" ]; then
                tmp=${'$'}(mktemp -d "${'$'}home/stage.XXXXXXXX")
                trap 'rm -rf "${'$'}tmp"' EXIT
                cat > "${'$'}tmp/archive.zip"
                mkdir "${'$'}tmp/content"
                unzip -oq "${'$'}tmp/archive.zip" -d "${'$'}tmp/content"
                mv "${'$'}tmp/content" "${'$'}dir"
                rm -rf "${'$'}tmp"
                trap - EXIT
            fi
            export INJECTOR_PLUGIN_DIR="${'$'}dir" INJECTOR_STATE_DIR="${'$'}home/state" PLUGIN_STATE_DIR="${'$'}home/state" INJECTOR_EVENT=${quote(event)}
            $enableEnvironment
            ${inputEnvironment(inputs).entries.joinToString("\n") { (key, value) -> "export $key=${quote(value)}" }}
            cd "${'$'}dir"
            exec </dev/null
            $refreshEnvironment
            $command
        """.trimIndent()
    }

    internal fun stageOnlyScript(installation: String, token: String, su: Boolean = true): String {
        UUID.fromString(installation)
        UUID.fromString(token)
        return """
            set -eu
            umask 077
            uid=${'$'}(id -u)
            ${if (su) "[ \"\$uid\" = 0 ] || exit 126" else ":"}
            if [ "${'$'}uid" = 0 ]; then base=/data/local; else base=/data/local/tmp; fi
            home=${'$'}base/injector-$token
            mkdir -p "${'$'}home/state"
            dir=${'$'}home/$installation
            if [ ! -d "${'$'}dir" ]; then
                tmp=${'$'}(mktemp -d "${'$'}home/stage.XXXXXXXX")
                trap 'rm -rf "${'$'}tmp"' EXIT
                cat > "${'$'}tmp/archive.zip"
                mkdir "${'$'}tmp/content"
                unzip -oq "${'$'}tmp/archive.zip" -d "${'$'}tmp/content"
                mv "${'$'}tmp/content" "${'$'}dir"
                rm -rf "${'$'}tmp"
                trap - EXIT
            fi
        """.trimIndent()
    }

    fun stageOnly(input: File, installation: String, token: String, stopped: () -> Boolean): PluginOutput =
        finish(ProcessBuilder("su", "-c", stageOnlyScript(installation, token)).redirectInput(input), stopped)

    /** Use the already staged installation that produced the failed package receipt. */
    fun miuiRefresh(plugin: InstalledPlugin, request: MiuiRefreshRecovery, challenge: String? = null,
                    launch: (ProcessBuilder) -> Process = ::start, pendingInspectorApk: File? = null): PluginOutput {
        val files = listOf("hook.sh", "payload.sha256", "activity-lists.jar")
            .associateWith { File(plugin.directory, it).readBytes() }
        val fingerprints = files.entries.joinToString("\n") { (path, bytes) -> "${catalogDigest(bytes)}  $path" }
        val framework = miuiFrameworkFingerprint(files.getValue("hook.sh").decodeToString())
        val script = miuiRefreshScript(plugin.stateDirectory.name, request, fingerprints, framework, challenge, pendingInspectorApk)
        return collect(launch(ProcessBuilder("su", "-c", script).redirectInput(nullFile)))
    }

    // The published shell hook pins the framework used by the bridge.
    internal fun miuiFrameworkFingerprint(hook: String): String {
        val guard = Regex("""echo '([0-9a-f]{64}  /system/framework/framework\.jar)' \| sha256sum -c - >/dev/null""")
        return hook.lineSequence().mapNotNull { guard.matchEntire(it)?.groupValues?.get(1) }.singleOrNull()
            ?: error("The installed MIUI hook has no recognized framework check.")
    }

    internal fun miuiRefreshScript(state: String, request: MiuiRefreshRecovery, fingerprints: String,
                                   framework: String, challenge: String?, pendingInspectorApk: File? = null): String {
        val home = "/data/local/injector-${UUID.fromString(state)}"
        val directory = "$home/${request.installationId}"
        val event = if (challenge == null) "enable" else "inspect-state"
        val command = if (challenge == null) {
            val journal = "$home/state/txn.journal"
            val expectedMagic = if (request.settledActive) "TXN2" else "TXN3"
            val inspectActive = if (request.settledActive) {
                val nonce = UUID.randomUUID().toString()
                val expected = "MIUI_STATE $nonce ${request.bootId} ACTIVE ${request.journalSha256}"
                """
                    INJECTOR_EVENT=inspect-state INJECTOR_INSPECT_ID=$nonce CLASSPATH="${'$'}dex" \
                        /system/bin/app_process /system/bin ActivityLists inspect-state "$home/state" '' 9<&9 \
                        >"${'$'}work/proof" 2>/dev/null || reject
                    elapsed=$(cut -d ' ' -f 6 "${'$'}work/proof") || reject
                    case "${'$'}elapsed" in ''|*[!0-9]*) reject ;; esac
                    printf '%s %s\n' '$expected' "${'$'}elapsed" | cmp -s - "${'$'}work/proof" || reject
                """.trimIndent()
            } else ""
            val pendingInspection = pendingInspectorApk?.let { apk ->
                require(!request.settledActive && apk.isAbsolute)
                val expected = "MIUI_PENDING_OBSERVED ${request.bootId} ${request.journalSha256} AFTERIMAGE"
                """
                    proof=$(CLASSPATH=${quote(apk.absolutePath)} /system/bin/app_process /system/bin \
                        app.smallthingz.injector.MiuiPendingInspection '${request.bootId}' '${request.journalSha256}') || reject
                    [ "${'$'}proof" = '$expected' ] || reject
                """.trimIndent()
            }.orEmpty()
            // Mirror the published enable launcher, with the precondition inside its FD 9 lock.
            """
                sha256sum -c payload.sha256 >/dev/null 2>&1 || reject
                printf '%s\n' ${quote(framework)} | sha256sum -c - >/dev/null 2>&1 || reject
                cd "$home/state" 2>/dev/null || reject
                [ -f activity-retention.lock ] && [ ! -L activity-retention.lock ] || reject
                exec 9<activity-retention.lock
                flock -n 9 9>&9 || reject
                [ -f "$journal" ] && [ ! -L "$journal" ] || reject
                [ "$(head -c 4 "$journal")" = $expectedMagic ] || reject
                [ "$(dd if="$journal" bs=1 skip=6 count=36 2>/dev/null)" = '${request.bootId}' ] || reject
                printf '%s\n' '${request.journalSha256}  $journal' | sha256sum -c - >/dev/null 2>&1 || reject
                $pendingInspection
                work=$(mktemp -d "$home/state/retention.XXXXXXXX")
                dex=${'$'}work/activity-lists.jar
                trap 'rm -f "${'$'}dex" "${'$'}work/proof"; rmdir "${'$'}work"' EXIT
                cp "$directory/activity-lists.jar" "${'$'}dex"
                chmod 400 "${'$'}dex"
                $inspectActive
                echo "MIUI stage: starting worker (enable)" >&2
                CLASSPATH="${'$'}dex" /system/bin/app_process /system/bin ActivityLists enable "$home/state" '' 9>&9
            """.trimIndent()
        } else {
            require(UUID.fromString(challenge).toString() == challenge)
            "export INJECTOR_INSPECT_ID=$challenge\n${hookCommand("hook.sh", "shell", inspect = true)}"
        }
        return """
            set -eu
            umask 077
            reject() { printf '%s\n' '$MIUI_REFRESH_NOT_DISPATCHED'; exit 125; }
            [ "$(id -u)" = 0 ] || reject
            [ "$(cat /proc/sys/kernel/random/boot_id)" = '${request.bootId}' ] || reject
            cd "$directory" 2>/dev/null || reject
            printf '%s\n' ${quote(fingerprints)} | sha256sum -c - >/dev/null 2>&1 || reject
            unset INJECTOR_UPDATE_ID INJECTOR_RECOVERY_HANDOFF INJECTOR_INSPECT_ID
            $CLEAR_EXPLICIT_ENABLE
            export INJECTOR_PLUGIN_DIR="$directory" INJECTOR_STATE_DIR="$home/state" PLUGIN_STATE_DIR="$home/state"
            export INJECTOR_EVENT=$event
            $command
        """.trimIndent()
    }

    internal fun localMiuiInspection(plugin: InstalledPlugin, boot: String, challenge: String): ProcessBuilder {
        val state = UUID.fromString(plugin.stateDirectory.name)
        val generation = UUID.fromString(plugin.installationId)
        require(UUID.fromString(boot).toString() == boot && UUID.fromString(challenge).toString() == challenge)
        val hashes = listOf("plugin.json", "hook.sh", "payload.sha256", "activity-lists.jar").joinToString("\n") {
            "${catalogDigest(File(plugin.directory, it).readBytes())}  $it"
        }
        val script = """
            set -eu
            [ "$(cat /proc/sys/kernel/random/boot_id)" = '$boot' ]
            home=/data/local/injector-$state
            cd "${'$'}home/$generation"
            ${stagedManifestLock()}
            printf '%s\n' ${quote(hashes)} | sha256sum -c - >/dev/null
            [ "$(head -c 4 "${'$'}home/state/txn.journal")" = TXN2 ]
            unset INJECTOR_UPDATE_ID INJECTOR_RECOVERY_HANDOFF
            $CLEAR_EXPLICIT_ENABLE
            export INJECTOR_EVENT=inspect-state INJECTOR_INSPECT_ID=$challenge
            export INJECTOR_PLUGIN_DIR="${'$'}home/$generation" INJECTOR_STATE_DIR="${'$'}home/state" PLUGIN_STATE_DIR="${'$'}home/state"
            exec /system/bin/sh ./hook.sh 8<&8
        """.trimIndent()
        return ProcessBuilder("su", "-c", script).redirectInput(nullFile)
    }

    private fun stagedManifestLock() = "exec 8<plugin.json\nflock -n 8 8<&8"

    fun inspectSettings(plugin: InstalledPlugin, challenge: String, committedInputs: String): Boolean {
        require(plugin.manifest.inspectsSessionlessSettings)
        val script = settingsInspectionScript(plugin.installationId, plugin.stateDirectory.name,
            requireNotNull(plugin.manifest.hooks.inspect), challenge, committedInputs)
        val output = finish(ProcessBuilder("su", "-c", script).redirectInput(nullFile))
        return output.code == 0 && output.text == "INSPECTED $challenge CONSISTENT\n"
    }

    internal fun settingsInspectionScript(installation: String, state: String, hook: String, challenge: String,
                                         committedInputs: String = "{}"): String {
        require(UUID.fromString(challenge).toString() == challenge)
        val home = "/data/local/injector-${UUID.fromString(state)}"
        val dir = "$home/${UUID.fromString(installation)}"
        val path = quote("./" + PluginManifest.path(hook))
        return """
            set -eu
            [ "$(id -u)" = 0 ]
            cd "$dir"
            ${stagedManifestLock()}
            export INJECTOR_PLUGIN_DIR="$dir" INJECTOR_STATE_DIR="$home/state" PLUGIN_STATE_DIR="$home/state"
            export INJECTOR_EVENT=inspect INJECTOR_INSPECT_ID=$challenge
            ${inputEnvironment(committedInputs).entries.joinToString("\n") { (key, value) -> "export $key=${quote(value)}" }}
            $CLEAR_EXPLICIT_ENABLE
            exec $path 8<&8
        """.trimIndent()
    }

    /** Both update operations execute the exact candidate already staged below the original state token. */
    fun liveUpdate(plugin: InstalledPlugin, token: String, inspect: Boolean, permit: File? = null): PluginOutput =
        finish(ProcessBuilder("su", "-c", liveUpdateScript(plugin, token, inspect, permit)).redirectInput(nullFile))

    internal fun liveUpdateScript(plugin: InstalledPlugin, token: String, inspect: Boolean, permit: File?): String {
        val generation = UUID.fromString(plugin.installationId)
        val state = UUID.fromString(plugin.stateDirectory.name)
        require(UUID.fromString(token).toString() == token)
        val hook = if (inspect) requireNotNull(plugin.manifest.liveUpdate).inspect else requireNotNull(plugin.manifest.hooks.configure)
        val inputs = PluginInputs.load(plugin).toString()
        val admission = if (inspect) "" else "[ -f ${quote(requireNotNull(permit).absolutePath)} ]"
        val home = "/data/local/injector-$state"
        return """
            set -eu
            umask 077
            [ "$(id -u)" = 0 ]
            cd "$home/$generation"
            ${stagedManifestLock()}
            $admission
            export INJECTOR_PLUGIN_DIR="$home/$generation" INJECTOR_STATE_DIR="$home/state" PLUGIN_STATE_DIR="$home/state"
            export INJECTOR_EVENT=${if (inspect) "inspect-update" else "configure"} INJECTOR_UPDATE_ID=$token
            $CLEAR_EXPLICIT_ENABLE
            ${inputEnvironment(inputs).entries.joinToString("\n") { (key, value) -> "export $key=${quote(value)}" }}
            /system/bin/sh ${quote("./" + PluginManifest.path(hook))} 8<&8
        """.trimIndent()
    }

    internal fun sessionScript(installation: String, token: String, hook: String, session: String,
                               inputs: String = "{}", runtime: String = "shell", inspect: Boolean = false): String {
        UUID.fromString(installation)
        UUID.fromString(token)
        require(UUID.fromString(session).toString() == session)
        val command = hookCommand(hook, runtime, inspect)
        return """
            set -eu
            umask 077
            [ "${'$'}(id -u)" = 0 ] || exit 126
            home=/data/local/injector-$token
            dir=${'$'}home/$installation
            [ -d "${'$'}dir" ] && [ -d "${'$'}home/state" ] || exit 125
            export LC_ALL=C INJECTOR_SESSION_PROTOCOL=stdin-lease-v1 INJECTOR_SESSION_ID=${quote(session)} INJECTOR_SESSION_LEASE_SECONDS=15
            export INJECTOR_PLUGIN_DIR="${'$'}dir" INJECTOR_STATE_DIR="${'$'}home/state" PLUGIN_STATE_DIR="${'$'}home/state" INJECTOR_EVENT=${if (inspect) "inspect" else "monitor"}
            $CLEAR_EXPLICIT_ENABLE
            ${inputEnvironment(inputs).entries.joinToString("\n") { (key, value) -> "export $key=${quote(value)}" }}
            cd "${'$'}dir"
            $command
        """.trimIndent()
    }

    fun session(installation: String, token: String, hook: String, session: String, inputs: String, runtime: String): Process =
        ProcessBuilder("su", "-c", sessionScript(installation, token, hook, session, inputs, runtime))
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.PIPE).start()

    // Separate from the plugin inspection protocol. A worker cannot claim this result.
    fun newBootBaseline(plugin: InstalledPlugin, nonce: String): Boolean {
        if (!BatteryRestorationInspection.supportsNewBoot(plugin)) return false
        val script = BatteryRestorationInspection.script(plugin, nonce, newBoot = true)
        val result = finish(ProcessBuilder("su", "-c", script).redirectInput(nullFile))
        return result.code == 0 && result.text == "INSPECTED $nonce NEW_BOOT_BASELINE\n"
    }

    fun inspectSession(plugin: InstalledPlugin, nonce: String): SessionInspection {
        val hook = plugin.manifest.hooks.inspect
        val script = if (hook != null) sessionScript(plugin.installationId, plugin.stateDirectory.name, hook, nonce,
            runtime = plugin.manifest.runtime, inspect = true)
        else BatteryRestorationInspection.script(plugin, nonce)
        return SessionInspection.read(finish(ProcessBuilder("su", "-c", script).redirectInput(nullFile)), nonce)
    }

    fun restoreSession(input: File, installation: String, token: String, hook: String, session: String,
                       inputs: String, runtime: String): PluginOutput {
        return finish(ProcessBuilder("su", "-c", restoreSessionScript(installation, token, hook, session, inputs, runtime)).redirectInput(input))
    }

    internal fun restoreSessionScript(installation: String, token: String, hook: String, session: String,
                                      inputs: String, runtime: String = "shell"): String {
        require(UUID.fromString(session).toString() == session)
        val env = "export LC_ALL=C INJECTOR_SESSION_PROTOCOL=stdin-lease-v1 INJECTOR_SESSION_LEASE_SECONDS=15 INJECTOR_SESSION_ID=" + quote(session)
        return env + "\n" + stageScript(installation, token, hook, runtime, "disable", true, inputs)
    }

    internal fun inputEnvironment(raw: String): Map<String, String> {
        require(raw.toByteArray(Charsets.UTF_8).size <= 32768) { "Plugin inputs too large" }
        val values = JSONObject(raw)
        return buildMap {
            put("INJECTOR_ANDROID_USER", (android.os.Process.myUid() / 100000).toString())
            put("INJECTOR_INPUTS", values.toString())
            for (key in values.keys()) {
                require(key.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,63}"))) { "Invalid input ID" }
                val value = values.get(key)
                require(value is String || value is Boolean || value is Number) { "Expected a scalar input" }
                val text = value.toString()
                require('\u0000' !in text) { "NUL is not supported in inputs" }
                put("INJECTOR_INPUT_$key", text)
            }
        }
    }

    const val LOG_LIMIT = 65536

    internal fun start(builder: ProcessBuilder): Process =
        builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.PIPE).start()

    // A launch failure is known-undispatched; collection failures after this point are not.
    internal fun finish(builder: ProcessBuilder, stopped: () -> Boolean = { false }): PluginOutput =
        collect(start(builder), stopped)

    /** Poll a pipe we own so an inherited writer cannot retain an app reader thread or FD after timeout. */
    internal fun finishWithEof(builder: ProcessBuilder, label: String): PluginOutput {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        try {
            val readFd = readEnd.fileDescriptor
            // The reviewed worker runs on API 36. Earlier APIs also have one exclusive, polled reader.
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val flags = Os.fcntlInt(readFd, OsConstants.F_GETFL, 0)
                Os.fcntlInt(readFd, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
            }
            val poll = StructPollfd().apply {
                fd = readFd
                events = OsConstants.POLLIN.toShort()
            }
            val polls = arrayOf(poll)
            val child = builder.redirectErrorStream(true)
                .redirectOutput(File("/proc/self/fd/${writeEnd.fd}")).start()
            return collectInventory(child, closeWriter = writeEnd::close, label = label) { buffer, timeoutMs ->
                try {
                    check(Os.poll(polls, timeoutMs) > 0) { "$label output timed out." }
                    Os.read(readFd, buffer, 0, buffer.size)
                } catch (error: ErrnoException) {
                    if (error.errno == OsConstants.EINTR || error.errno == OsConstants.EAGAIN) null else throw error
                }
            }
        } finally {
            for (descriptor in pipe) runCatching { descriptor.close() }.onFailure {
                android.util.Log.w("PluginProcess", "Could not close the $label pipe", it)
            }
        }
    }

    internal fun collectInventory(child: Process, closeWriter: () -> Unit, nanoTime: () -> Long = System::nanoTime,
                                  label: String = "MIUI refresh", read: (ByteArray, Int) -> Int?): PluginOutput {
        val output = ByteArrayOutputStream()
        val deadline = nanoTime() + TimeUnit.SECONDS.toNanos(90)
        fun remainingMs(): Int {
            val left = deadline - nanoTime()
            check(left > 0) { "$label completion timed out." }
            return TimeUnit.NANOSECONDS.toMillis(left).coerceAtLeast(1).toInt()
        }
        try {
            closeWriter()
            val buffer = ByteArray(8192)
            while (true) {
                val size = read(buffer, remainingMs()) ?: continue
                if (size == 0) break // read(2) EOF, including when the buffer limit was reached.
                output.write(buffer, 0, minOf(size, LOG_LIMIT - output.size()))
            }
            check(child.waitFor(remainingMs().toLong(), TimeUnit.MILLISECONDS)) { "$label exit timed out." }
            return PluginOutput(child.exitValue(), output.toByteArray())
        } catch (error: Exception) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            throw PluginUnknown("$label completion could not be collected. Side effects may have occurred.",
                output.toByteArray()).apply { initCause(error) }
        } finally {
            runCatching { if (child.isAlive) child.destroyForcibly() }
                .onFailure { android.util.Log.w("PluginProcess", "Could not retire the $label process", it) }
        }
    }

    internal fun collect(process: Process, stopped: () -> Boolean = { false },
                         nanoTime: () -> Long = System::nanoTime,
                         cleanupDiagnostic: (Exception) -> Unit = {
                             android.util.Log.w("PluginProcess", "Hook cleanup failed after completion", it)
                         }): PluginOutput {
        val output = ByteArrayOutputStream()
        var stream: java.io.InputStream? = null
        var primary: Throwable? = null
        fun unconfirmed(cause: Exception) = PluginUnknown(
            "Hook completion could not be collected. Side effects may have occurred.", output.toByteArray()
        ).apply { initCause(cause) }
        try {
            val chunk = ByteArray(8192)
            val deadline = nanoTime() + TimeUnit.SECONDS.toNanos(90)
            val input = process.inputStream.also { stream = it }
            while (true) {
                if (stopped()) throw java.util.concurrent.CancellationException("Stopped while collecting process completion")
                val ended = !process.isAlive
                var remaining = input.available()
                while (remaining > 0) {
                    val size = input.read(chunk, 0, minOf(chunk.size, remaining))
                    if (size <= 0) break
                    output.write(chunk, 0, minOf(size, LOG_LIMIT - output.size()))
                    remaining -= size
                }
                if (ended) return PluginOutput(process.exitValue(), output.toByteArray())
                if (nanoTime() >= deadline) {
                    // The child may exit while its output is drained or the clock is sampled.
                    // Collect its actual code and final bytes on the next pass; a live child
                    // still times out, regardless of any success-looking text it printed.
                    if (!process.isAlive) continue
                    throw PluginUnknown("Hook timed out. Side effects may have occurred.", output.toByteArray())
                }
                if (input.available() == 0) process.waitFor(20, TimeUnit.MILLISECONDS)
            }
        } catch (error: Throwable) {
            val failure = when (error) {
                is PluginUnknown, is java.util.concurrent.CancellationException -> error
                is Exception -> {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    unconfirmed(error)
                }
                else -> error
            }
            primary = failure
            throw failure
        } finally {
            fun cleanup(action: () -> Unit) {
                try { action() } catch (error: Exception) {
                    val failure = primary
                    if (failure != null) {
                        if (failure !== error) failure.addSuppressed(error)
                    } else {
                        // Exit and output are already known. Diagnostics must not change that result.
                        runCatching { cleanupDiagnostic(error) }
                    }
                }
            }
            // Attempt both cleanups without replacing the original timeout/cancellation or its output.
            cleanup { if (process.isAlive) process.destroyForcibly() }
            cleanup { stream?.close() }
        }
    }

    fun shizuku(context: Context, file: File, installation: String, token: String, hook: String,
                runtime: String, event: String, inputs: String = "{}"): PluginOutput {
        check(Shizuku.pingBinder() && Shizuku.getVersion() >= 13 &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { "Shizuku v13 authorization required" }
        val args = Shizuku.UserServiceArgs(ComponentName(context, PluginProcessService::class.java))
            .daemon(false).processNameSuffix("plugin").tag("plugin-${UUID.randomUUID()}").version(1)
        val connected = ArrayBlockingQueue<IBinder>(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { connected.offer(binder) }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        Shizuku.bindUserService(args, connection)
        try {
            val binder = connected.poll(12, TimeUnit.SECONDS) ?: error("Shizuku service unavailable")
            val pipe = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { stream ->
                try {
                    pipe[1].use { output ->
                        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                            IPluginProcess.Stub.asInterface(binder).launch(input, output, installation, token, hook, runtime, event, inputs)
                        }
                    }
                    val poll = android.system.StructPollfd().apply { fd = stream.fd; events = android.system.OsConstants.POLLIN.toShort() }
                    check(android.system.Os.poll(arrayOf(poll), 100_000) > 0)
                    val data = DataInputStream(stream)
                    val code = data.readInt()
                    val length = data.readInt()
                    require(length in 0..LOG_LIMIT)
                    val bytes = ByteArray(length).also(data::readFully)
                    if (code < 0) throw PluginUnknown("Shizuku hook outcome unknown", bytes)
                    return PluginOutput(code, bytes)
                } catch (e: PluginUnknown) { throw e }
                catch (e: Exception) { throw PluginUnknown("Shizuku execution unconfirmed: ${e.message}") }
            }
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
            runCatching { Shizuku.unbindUserService(args, connection, false) }
        }
    }
}
