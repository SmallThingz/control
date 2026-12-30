package dev.aicore.app.phone

import android.content.Context
import android.system.Os
import java.io.File
import java.nio.file.Paths
import org.json.JSONObject

internal data class PhoneFileRoute(val scope: String, val root: String) {
    fun helperJson() = JSONObject().put("scope", scope).put("root", root)
        .put("owner_uid", Os.getuid()).put("owner_gid", Os.getgid())
}

internal data class PhoneFileDestination(val path: String, val route: PhoneFileRoute?)

internal data class PhoneFileRoutes(
    val androidUid: Int, val filesRoot: String, val mountedPrimary: String?,
    val allFiles: Boolean, val termuxUid: Int?, val verifiedRoot: Boolean,
) {
    fun json() = JSONObject().put("android_uid", androidUid).put("files_root", filesRoot)
        .put("mounted_primary", mountedPrimary ?: JSONObject.NULL).put("all_files", allFiles)
        .put("termux_uid", termuxUid ?: JSONObject.NULL).put("verified_root", verifiedRoot)

    // The router sends canonical absolute paths, including for aliases and cd.
    // Never pass a peer-provided root or an alternative spelling to the helper.
    fun permits(route: PhoneFileRoute, path: String, mutation: Boolean, target: String, uid: Int): Boolean {
        if (androidUid % 100000 !in 10000..19999 || !path.startsWith('/') ||
            path.any { Character.isISOControl(it) } || path.drop(1).split('/').any { it in setOf("", ".", "..") }) return false
        val user = androidUid / 100000
        val privateBase = "/data/user/$user"
        val pkg = filesRoot.substringBeforeLast('/').substringAfterLast('/')
        if (pkg !in setOf("app.smallthingz.control", "app.smallthingz.control.diagnostic",
                "app.smallthingz.control.uiqa.cloud")) return false
        val control = "$pkg/files"
        if (filesRoot != "$privateBase/$control" && !(user == 0 && filesRoot == "/data/data/$control")) return false
        if (path != route.root && !path.startsWith(route.root + "/") || mutation && path == route.root) return false
        when (route.scope) {
            "termux" -> return route.root in setOf("$privateBase/com.termux/files/home", "$privateBase/com.termux/files/usr") &&
                target == "termux" && uid == termuxUid && uid != androidUid && uid / 100000 == user && uid % 100000 in 10000..19999
            "control" -> if (route.root != filesRoot) return false
            "shared" -> {
                if (!allFiles || route.root != mountedPrimary || route.root != "/storage/emulated/$user") return false
                val parts = path.removePrefix(route.root).trimStart('/').split('/')
                if (parts.first().equals("Android", true) && !parts.getOrNull(1).equals("media", true)) return false
            }
            else -> return false
        }
        return when (target) {
            "android" -> uid == androidUid
            "root" -> mutation && verifiedRoot && uid == 0
            else -> false
        }
    }

    // An explicit legacy mode can still address its ordinary filesystem. Only
    // recognized managed namespaces acquire a scope, including through legacy aliases.
    fun explicitDestination(path: String, cwd: String): PhoneFileDestination? {
        if (!cwd.startsWith('/') || cwd.any { Character.isISOControl(it) } ||
            path.isEmpty() || path.any { Character.isISOControl(it) }) return null
        val absolute = Paths.get(cwd).resolve(path).toString()
        val normalized = Paths.get(absolute).normalize().toString()
        val user = androidUid / 100000
        val privateBase = "/data/user/$user"
        val primary = "/storage/emulated/$user"
        val pkg = filesRoot.substringBeforeLast('/').substringAfterLast('/')
        val aliases = mutableListOf<Pair<String, PhoneFileRoute>>()
        val appRoute = PhoneFileRoute("control", filesRoot)
        aliases += "$privateBase/$pkg/files" to appRoute
        if (user == 0) aliases += "/data/data/$pkg/files" to appRoute
        for (dir in listOf("home", "usr")) {
            val route = PhoneFileRoute("termux", "$privateBase/com.termux/files/$dir")
            aliases += route.root to route
            if (user == 0) aliases += "/data/data/com.termux/files/$dir" to route
        }
        val shared = PhoneFileRoute("shared", primary)
        for (alias in listOf("/sdcard", "/storage/self/primary", primary, "/data/media/$user",
            "/mnt/user/$user/primary", "/mnt/pass_through/$user/emulated/$user") +
            listOf("default", "read", "write", "full").map { "/mnt/runtime/$it/emulated/$user" }) {
            aliases += alias to shared
        }
        fun below(value: String, root: String) = value == root || value.startsWith(root + "/")
        val match = aliases.firstOrNull { below(normalized, it.first) }
        if (match != null) {
            if (".." in absolute.split('/')) return null
            val (alias, route) = match
            return PhoneFileDestination(route.root + normalized.removePrefix(alias), route)
        }
        if (aliases.any { below(absolute, it.first) }) return null
        if (listOf("/storage", "/data/media", "/mnt/runtime", "/mnt/user", "/mnt/pass_through", "/mnt/media_rw")
            .any { below(normalized, it) }) return null
        if (Regex("^/data/(?:user/[0-9]+|data)/(?:app\\.smallthingz\\.control(?:\\.diagnostic|\\.uiqa\\.cloud)?|com\\.termux)/files(?:/.*)?$").matches(normalized)) return null
        return PhoneFileDestination(path, null)
    }

    companion object {
        fun observe(context: Context, targets: Set<String>, rootVerified: Boolean): PhoneFileRoutes =
            observeForScope(context, targets, rootVerified, null)

        /** Scope-limited facts are only for revalidating an already resolved
         * original route. Do not use them for route discovery or path mapping. */
        fun observeForScope(context: Context, targets: Set<String>, rootVerified: Boolean, scope: String?): PhoneFileRoutes =
            observeFacts(Os.getuid(), context.filesDir.absolutePath, targets, rootVerified, scope,
                { SharedFilesAccess.observeMountedPrimary(context) },
                { SharedFilesAccess.observeCardState(context, it) },
                { termuxReady(TermuxWorkspace.accessState(context)) },
                { TermuxWorkspace.observeShellIdentity(context) })

        internal fun termuxReady(state: String): Boolean = when (state) {
            "probe_required" -> true
            "unknown" -> throw IllegalStateException("Termux route observation unavailable")
            else -> false
        }

        internal fun observeFacts(uid: Int, filesRoot: String, targets: Set<String>, rootVerified: Boolean,
            scope: String?, mounted: () -> File?, storageGranted: (File?) -> Boolean?,
            termuxReady: () -> Boolean, termuxIdentity: () -> Int?): PhoneFileRoutes {
            val shared = scope == null || scope == "shared"
            val volume = if (shared) mounted() else null
            val primary = volume?.absolutePath?.takeIf { it == "/storage/emulated/${uid / 100000}" }
            val termux = if ((scope == null || scope == "termux") && "termux" in targets && termuxReady())
                termuxIdentity()?.takeIf { it != uid && it / 100000 == uid / 100000 && it % 100000 in 10000..19999 }
            else null
            return PhoneFileRoutes(uid, filesRoot, primary, shared && storageGranted(volume) == true,
                termux, "root" in targets && rootVerified)
        }
    }
}
