package dev.aicore.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Keeps the one direct-su child admitted by a foreground Start, with no background acquisition. */
internal class BackgroundDirectRootProtection(context: Context, val session: PhoneSession) : AutoCloseable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val active = AtomicBoolean(true)
    private val pipe = AtomicReference<RootDozePipe?>(null)
    private var verified: RootDozePipe? = null
    private var lease: BackgroundSessionProtection.Lease<PhoneSession>? = null
    private var renewing = false

    fun isOpen() = active.get()

    fun prepare(su: String) {
        main.postDelayed({ if (!renewing) close() }, this, 15_000L)
        worker.execute {
            val uid = Process.myUid()
            val pkg = app.packageName
            if (!active.get() || app.packageManager.getPackagesForUid(uid)?.singleOrNull() != pkg) {
                main.post { close() }
                return@execute
            }
            val channel = RootDozePipe.open(su, pkg, uid / 100_000, uid % 100_000)
            if (channel == null) {
                main.post { close() }
                return@execute
            }
            pipe.set(channel)
            if (!active.get() || !channel.verify(active::get)) {
                channel.close()
                main.post { close() }
                return@execute
            }
            main.post {
                if (!active.get()) return@post
                verified = channel
                startRenewal()
            }
        }
    }

    fun attach(lease: BackgroundSessionProtection.Lease<PhoneSession>) {
        if (lease.session !== session || !active.get()) return
        this.lease = lease
        startRenewal()
    }

    private fun startRenewal() {
        if (renewing) return
        val current = lease ?: return
        val channel = verified ?: return
        renewing = true
        val authorized = { active.get() && current.isActive() && channel.isAlive() }
        BackgroundDozeRenewal(
            active = { active.get() && current.isActive() },
            authorization = { authorized.takeIf { authorized() } },
            readLimit = { approved, done ->
                exchange(channel, approved, { channel.protocol.limit(approved) }, done)
            },
            applyLease = { duration, approved, done ->
                exchange(channel, approved, { channel.protocol.apply(duration, approved) }, done)
            },
            schedule = { delay, work ->
                main.postDelayed({ if (channel.isAlive()) work() else close() }, this, delay)
            },
        ).renew()
    }

    private fun <Result> exchange(channel: RootDozePipe, approved: () -> Boolean, run: () -> Result, done: (Result) -> Unit) {
        worker.execute {
            if (!approved()) {
                main.post { close() }
                return@execute
            }
            val outcome = run()
            val verified = channel.protocol.verified
            main.post {
                if (!active.get()) return@post
                if (!verified || !channel.isAlive()) close()
                else done(outcome)
            }
        }
    }

    override fun close() {
        if (!active.getAndSet(false)) return
        main.removeCallbacksAndMessages(this)
        pipe.getAndSet(null)?.close()
        worker.shutdownNow()
    }
}

private class RootDozePipe(private val process: java.lang.Process) : AutoCloseable {
    private val open = AtomicBoolean(true)
    private val input = process.inputStream
    private val output = process.outputStream
    val protocol = DirectRootDozeProtocol { request, approved ->
        runCatching {
            if (!approved() || !isAlive()) return@runCatching null
            output.write("$request\n".toByteArray(Charsets.US_ASCII))
            output.flush()
            readLine(SystemClock.elapsedRealtime() + 4_000L, approved)
        }.getOrNull()
    }

    fun verify(approved: () -> Boolean): Boolean =
        protocol.verify(runCatching { readLine(SystemClock.elapsedRealtime() + 8_000L, approved) }.getOrNull())

    fun isAlive() = open.get() && process.isAlive

    private fun readLine(deadline: Long, approved: () -> Boolean): String? {
        val bytes = ByteArrayOutputStream(128)
        while (open.get() && approved() && SystemClock.elapsedRealtime() < deadline && bytes.size() < 256) {
            if (input.available() == 0) {
                if (process.waitFor(25L, TimeUnit.MILLISECONDS) && input.available() == 0) return null
                continue
            }
            when (val byte = input.read()) {
                -1 -> return null
                10 -> return bytes.toString("US-ASCII").trimEnd('\r')
                else -> bytes.write(byte)
            }
        }
        return null
    }

    override fun close() {
        if (!open.getAndSet(false)) return
        // EOF is the normal cancellation path. Reap only this owned su wrapper.
        runCatching { output.close() }
        runCatching { if (process.isAlive) process.destroy() }
        runCatching { input.close() }
    }

    companion object {
        fun open(su: String, packageName: String, user: Int, appId: Int) = runCatching {
            val process = ProcessBuilder(su, "-c", rootDozeScript(packageName, user, appId)).externalChildEnvironment()
                .directory(File("/")).redirectErrorStream(true).start()
            RootDozePipe(process)
        }.getOrNull()
    }
}

private fun rootDozeScript(packageName: String, user: Int, appId: Int) = """
    [ "${'$'}(/system/bin/id -u)" = 0 ] || exit 126
    printf '%s\n' '$ROOT_DOZE_VERIFIED'
    while IFS= read -r -t 240 request; do
        case "${'$'}request" in
            limit)
                cap="${'$'}(${backgroundDozeLimitCommand(appId)})"
                printf 'limit:'
                printf '%s' "${'$'}cap" | /system/bin/tr '\n' '|'
                printf '\n'
                ;;
            renew:*)
                duration=${'$'}{request#renew:}
                case "${'$'}duration" in
                    ''|*[!0-9]*) exit 125 ;;
                esac
                [ "${'$'}duration" -ge 5000 ] && [ "${'$'}duration" -le 300000 ] || exit 125
                [ "${'$'}(/system/bin/id -u)" = 0 ] || exit 126
                if /system/bin/cmd deviceidle tempwhitelist -u $user -d "${'$'}duration" ${RootShell.quote(packageName)} >/dev/null 2>&1; then
                    printf 'applied\n'
                else
                    printf 'unsupported\n'
                fi
                ;;
            *) exit 125 ;;
        esac
    done
""".trimIndent()
