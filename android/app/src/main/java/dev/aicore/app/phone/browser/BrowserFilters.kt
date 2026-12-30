package dev.aicore.app.phone.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.aicore.app.phone.newIdleSerialWorker
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

internal object BrowserFilters {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val RETRY_MS = 15 * 60_000L
    val intervals = listOf(6, 12, 24, 72, 168)
    private val worker = newIdleSerialWorker()
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val busy = AtomicBoolean()
    private var cache: Cache? = null

    private fun preferences(context: Context) =
        context.getSharedPreferences("browser-filters", Context.MODE_PRIVATE)

    fun intervalHours(context: Context): Int =
        preferences(context).getInt("hours", 24).takeIf { it in intervals } ?: 24

    fun setIntervalHours(context: Context, hours: Int) {
        require(hours in intervals)
        preferences(context).edit().putInt("hours", hours).apply()
        start(context)
    }

    fun start(context: Context) {
        if (!busy.compareAndSet(false, true)) return
        val app = context.applicationContext
        worker.execute {
            var delay = RETRY_MS
            try {
                val current = cache ?: Cache(
                    File(app.noBackupFilesDir, "browser-filters"), sources, ::download, BrowserFilterEngine::load
                ).also { cache = it }
                current.refresh(intervalHours(app), System.currentTimeMillis())
                delay = current.nextCheck(intervalHours(app), System.currentTimeMillis())
            } catch (e: Exception) {
                Log.w("BrowserFilters", "Filter update failed (" + e.javaClass.simpleName + ")")
            } finally {
                handler.removeCallbacksAndMessages(this)
                handler.postAtTime({ start(app) }, this, SystemClock.uptimeMillis() + delay)
                busy.set(false)
            }
        }
    }

    // Network requests are confined to the built-in HTTPS catalog. Never interpret
    // a downloaded include directive, redirect or imported filename as a URL.
    private fun download(url: String, file: File) {
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode != 200 || connection.contentLengthLong > MAX_BYTES ||
                connection.contentType.orEmpty().contains("html", ignoreCase = true)) throw IOException()
            connection.inputStream.use { copyBounded(it, file, connection.contentLengthLong) }
        } finally {
            connection.disconnect()
        }
    }

    internal fun copyBounded(input: InputStream, file: File, expected: Long) {
        val buffer = ByteArray(32 * 1024)
        var total = 0
        file.outputStream().use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                total += count
                require(total <= MAX_BYTES)
                output.write(buffer, 0, count)
            }
        }
        require(total > 0 && (expected < 0 || expected == total.toLong()))
    }

    private fun validate(file: File): Boolean {
        require(file.length() in 1..MAX_BYTES.toLong())
        var rule = false
        var commentsOnly = true
        InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder()).buffered().useLines { lines ->
            for (line in lines) {
                require(line.length <= 65536 && '\u0000' !in line)
                val text = line.trimStart('\uFEFF', ' ', '\t')
                if (text.isEmpty() || text.startsWith('!') || text.startsWith('[')) continue
                commentsOnly = false
                require(!text.startsWith('<') && !text.startsWith('{'))
                if (!rule && text.any { it in "#@|^$.*" }) rule = true
            }
        }
        // A component can include a placeholder such as Brave's desktop
        // unbreak list. The combined component must still have real rules.
        require(rule || commentsOnly)
        return rule
    }

    internal class Cache(
        private val directory: File,
        private val groups: Map<String, List<String>>,
        private val fetch: (String, File) -> Unit,
        private val load: (List<File>) -> Boolean,
    ) {
        private var loaded = emptyList<Triple<String, Long, Long>>()
        private var retryAfter = 0L

        private fun stamp(files: List<File>) = files.map { Triple(it.name, it.length(), it.lastModified()) }

        fun nextCheck(hours: Int, now: Long): Long {
            val interval = TimeUnit.HOURS.toMillis(hours.toLong())
            return groups.keys.minOf { name ->
                val age = now - File(directory, name).lastModified()
                if (age < 0 || age >= interval) RETRY_MS else interval - age
            }.coerceAtLeast(1_000L)
        }

        fun refresh(hours: Int, now: Long) {
            require(hours in intervals)
            check(directory.isDirectory || directory.mkdirs())
            // Imported custom rules and retired components remain local. Only
            // catalog filenames can be replaced, and user rules are applied last.
            val existing = directory.listFiles().orEmpty().filter {
                it.isFile && it.extension == "txt" && it.length() in 1..MAX_BYTES.toLong()
            }.sortedBy { it.name }.associateBy { it.name }
            fun ordered(files: Map<String, File>) = files.toSortedMap().values.sortedBy { it.name == "custom.txt" }
            val current = ordered(existing)
            val signature = stamp(current)
            if (signature != loaded && current.isNotEmpty() && load(current)) loaded = signature
            if (retryAfter - now in 1..RETRY_MS) return
            val interval = TimeUnit.HOURS.toMillis(hours.toLong())
            val due = groups.filterKeys { name ->
                val last = existing[name]?.lastModified() ?: 0L
                last <= 0L || now < last || now - last >= interval
            }
            if (due.isEmpty()) return
            retryAfter = now + RETRY_MS
            val staging = File(directory, ".update")
            check(staging.deleteRecursively() && staging.mkdir())
            try {
                // A URL is attempted at most once per refresh. Null is an
                // actual failed source in this pass, never a persistent cache.
                val attempts = mutableMapOf<String, Pair<File, Boolean>?>()
                val replacements = mutableMapOf<String, File>()
                var downloaded = 0L
                for ((name, urls) in due) {
                    val candidate = File(staging, name)
                    try {
                        var hasRules = false
                        candidate.outputStream().use { output ->
                            for (url in urls) {
                                if (!attempts.containsKey(url)) {
                                    val file = File(staging, attempts.size.toString())
                                    attempts[url] = try {
                                        require(downloaded < 40L * 1024 * 1024)
                                        // Count staged partial bytes too if the
                                        // source fails after writing them.
                                        try { fetch(url, file) } finally { downloaded += file.length() }
                                        file to validate(file)
                                    } catch (_: IOException) {
                                        null
                                    } catch (_: IllegalArgumentException) {
                                        null
                                    }
                                }
                                val (part, active) = attempts[url]
                                    ?: throw IOException("Filter source unavailable this refresh")
                                hasRules = hasRules || active
                                require(output.channel.position() + part.length() + 1 <= MAX_BYTES)
                                part.inputStream().use { it.copyTo(output) }
                                output.write(10)
                            }
                            output.fd.sync()
                        }
                        // Catch a truncated but superficially valid filter response.
                        require(hasRules && candidate.length() >= (existing[name]?.length() ?: 0L) / 2)
                        replacements[name] = candidate
                    } catch (_: IOException) {
                        continue
                    } catch (_: IllegalArgumentException) {
                        continue
                    }
                }
                if (replacements.isEmpty() || !load(ordered(existing + replacements))) return
                for ((name, candidate) in replacements) {
                    Files.move(candidate.toPath(), File(directory, name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                }
                loaded = stamp(ordered(existing + replacements.mapValues { File(directory, it.key) }))
                if (replacements.size == due.size) retryAfter = 0L
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    // Public sources from Brave's list catalog. Preserve component filenames
    // so a locally imported snapshot can be refreshed in place.
    private const val RAW = "https://raw.githubusercontent.com"
    private const val UBO = "$RAW/uBlockOrigin/uAssets/master"
    private const val BRAVE = "$RAW/brave/adblock-lists/master"
    private const val EASY = "$RAW/easylist/easylist/master"
    internal val sources = mapOf(
        // Brave Default Adblock Filters
        "iodkpdagapdfkphljnddpjlldadblomo.txt" to listOf(
            "$UBO/filters/filters.txt",
            "$UBO/filters/filters-2020.txt",
            "$UBO/filters/filters-2021.txt",
            "$UBO/filters/filters-2022.txt",
            "$UBO/filters/filters-2023.txt",
            "$UBO/filters/filters-2024.txt",
            "$UBO/filters/filters-2025.txt",
            "$UBO/filters/filters-2026.txt",
            "$UBO/filters/filters-general.txt",
            "$UBO/filters/badware.txt",
            "$UBO/filters/resource-abuse.txt",
            "$UBO/filters/unbreak.txt",
            "$UBO/filters/quick-fixes.txt",
            "$UBO/filters/ubo-link-shorteners.txt",
            "https://easylist.to/easylist/easylist.txt",
            "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-agh-online.txt",
            "$BRAVE/brave-unbreak.txt",
            "$BRAVE/brave-lists/brave-specific.txt",
            "$BRAVE/brave-lists/brave-social.txt",
            "$BRAVE/brave-lists/brave-unbreak.txt",
            "$BRAVE/brave-lists/brave-android-specific.txt",
            "$BRAVE/brave-lists/brave-sugarcoat.txt",
        ),
        // Brave Default Privacy Filters
        "kihnoaefogbkmblfimmibknnmkllbhlf.txt" to listOf(
            "https://easylist.to/easylist/easyprivacy.txt",
            "$UBO/filters/privacy.txt",
        ),
        // Brave First Party Adblock Filters
        "adcocjohghhfpidemphmcmlmhnfgikei.txt" to listOf(
            "$BRAVE/brave-lists/brave-firstparty.txt",
            "$BRAVE/brave-lists/brave-firstparty-regional.txt",
        ),
        // Cookie notice blocker
        "cdbbhgbmjhfnhnmgeddbliobbofkgdhe.txt" to listOf(
            "https://secure.fanboy.co.nz/fanboy-cookiemonster_ubo.txt",
            "$UBO/filters/annoyances-cookies.txt",
            "$BRAVE/brave-lists/brave-cookie-specific.txt",
        ),
        // Cookie notice supplemental resources
        "kngnhekncocklpapdojnmkldddmkfkcb.txt" to listOf(
            "$BRAVE/brave-lists/brave-elc-resources.txt",
        ),
        // Brave cookie notice blocker exceptions
        "bbdbpabdgchlfdnodilcdnfhlkmggbaj.txt" to listOf(
            "$BRAVE/brave-lists/brave-cookie-notice-blocker-exceptions.txt",
        ),
        // Annoying distractions blocker
        "omoaeaghhgmiojkeaemjkpkmelmalbgo.txt" to listOf(
            "https://secure.fanboy.co.nz/fanboy-annoyance_ubo.txt",
            "$UBO/filters/annoyances-cookies.txt",
            "$BRAVE/brave-lists/brave-cookie-specific.txt",
            "$UBO/filters/annoyances-others.txt",
        ),
        // Newsletter popup blocker
        "kdddfellohomdnfkdhombbddhojklibj.txt" to listOf(
            "https://secure.fanboy.co.nz/fanboy-newsletter.txt",
        ),
        // Mobile app promo blocker
        "bfpgedeaaibpoidldhjcknekahbikncb.txt" to listOf(
            "https://secure.fanboy.co.nz/fanboy-mobile-notifications.txt",
        ),
        // Social media blocker
        "nbkknaieglghmocpollinelcggiehfco.txt" to listOf(
            "https://easylist-downloads.adblockplus.org/fanboy-social.txt",
        ),
        // YouTube Shorts blocker
        "almolcgbkikkhliiibfjkohebgklegam.txt" to listOf(
            "$BRAVE/brave-lists/yt-shorts.txt",
        ),
        // YouTube Playables blocker
        "abhafnnblaoofkgacbenbhhalbohmail.txt" to listOf(
            "$EASY/custom-lists/youtube-playables.txt",
        ),
        // YouTube autodubbed videos blocker
        "gdmleoblaklbnepkfgceepngljjmgfpg.txt" to listOf(
            "$EASY/custom-lists/youtube-autodubbed.txt",
        ),
        // YouTube members-only video blocker
        "pbkpnahgockepdffchhnmjfgocmdbdhc.txt" to listOf(
            "$EASY/custom-lists/youtube-membersonly.txt",
        ),
        // YouTube distractions elements blocker (mobile-only)
        "cpapfkpkeaajehipopnaiihfmbfbnkdp.txt" to listOf(
            "$BRAVE/brave-lists/yt-distracting.txt",
        ),
        // Tracking URL blocker
        "acjngemejiflkehbcbomjgkbfhjlgioh.txt" to listOf(
            "$RAW/AdguardTeam/FiltersRegistry/master/filters/filter_17_TrackParam/filter.txt",
        ),
        // Chat app blocker
        "cjoooeeofnfjohnalnghhmdlalopplja.txt" to listOf(
            "$EASY/fanboy-addon/fanboy_chatapps_third-party.txt",
        ),
        // Hindi website ad blocker
        "femdbljnkmindcakmnbjhfefepeaicnm.txt" to listOf(
            "https://easylist-downloads.adblockplus.org/indianlist.txt",
        ),
        // Adblock Only Mode supplemental list
        "abpgbgfjeilgidgbehnjbbompbcimfjl.txt" to listOf(
            "$EASY/easyprivacy/easyprivacy_trackingservers_admiral.txt",
        ),
        // Experimental ad blocker
        "jcfckfokjmopfomnoebdkdhbhcgjfnbi.txt" to listOf(
            "$BRAVE/brave-lists/experimental.txt",
        ),
        // EasyList
        "subscription-d830652ca9effb01.txt" to listOf(
            "https://easylist.to/easylist/easylist.txt",
        ),
        // EasyPrivacy
        "subscription-36abbf9cea0f994d.txt" to listOf(
            "https://easylist.to/easylist/easyprivacy.txt",
        ),
        // Online Malicious URL Blocklist
        "subscription-4badf28914ee283d.txt" to listOf(
            "$UBO/thirdparties/urlhaus-filter/urlhaus-filter-online.txt",
        ),
        // uBlock₀ filters – Badware risks
        "subscription-6ac8f9428bd0f4d4.txt" to listOf(
            "$UBO/filters/badware.txt",
        ),
        // uBlock filters
        "subscription-556e73d33cbc095a.txt" to listOf(
            "$UBO/filters/filters.txt",
        ),
    )
}
