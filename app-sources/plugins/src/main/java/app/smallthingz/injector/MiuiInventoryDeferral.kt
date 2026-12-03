package app.smallthingz.injector

internal const val MIUI_INVENTORY_PACKAGE = "0d6629bc18e0c7059bd3a839149da9e10a44cbde535568a88b3c32926d6015e5"
// The pinned hook verifies its JAR with the pinned digest file before starting the worker.
internal const val MIUI_INVENTORY_HOOK = "97ec995e6541ca7c817d737c2d92945b5342abcf6dbbb23e38dbf5a9c993d64b"
internal const val MIUI_INVENTORY_PAYLOAD_DIGEST = "0e96cf5b7ed9eee370b19609a731158541833d2f75df309f26debb4540cf20b2"
internal const val MIUI_INVENTORY_EXIT = 75
internal const val MIUI_INVENTORY_STATUS = "inventory_deferred"
internal const val MIUI_INVENTORY_REASON = "Installed packages changed during the scan. No controller write was attempted."
// The terminal receipt is also the durable scheduling intent until a later controller operation starts.
internal const val PENDING_MIUI_INVENTORY_RETRY = """
    SELECT key FROM (SELECT key,event,status FROM receipts WHERE id=?1 AND generation=?2
        AND event IN ('enable','disable','run','boot','interval','configure')
        ORDER BY revision DESC, rowid DESC LIMIT 1)
    WHERE event='interval' AND status='$MIUI_INVENTORY_STATUS'
        AND key NOT GLOB ('@job/' || ?2 || '/packages/retry/*')
"""
internal const val MIUI_REFRESH_CHALLENGE = "INJECTOR_REFRESH_CHALLENGE"
private const val UUID_PATTERN = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
private val bootLine = Regex("INJECTOR_REFRESH_BOOT ($UUID_PATTERN) ($UUID_PATTERN)")
private val deferredLine = Regex("MIUI_INVENTORY_DEFERRED ($UUID_PATTERN) ($UUID_PATTERN) ($UUID_PATTERN) [0-9a-f]{64}")

internal class MiuiInventoryDeferred(val log: String) : Exception(MIUI_INVENTORY_REASON)

internal const val LOCAL_MIUI_PAYLOAD_DIGEST = "cf47512ac94c9392976f8c4092abceb2b44d0bff606af4ec19f41bf51215080f"

internal fun InstalledPlugin.isReviewedLocalMiui(): Boolean = manifest.id == MIUI_RETENTION_ID &&
    sourcePin == null && localProvenance?.reviewedPackage() != null

internal fun acceptsMiuiInventoryProtocol(plugin: InstalledPlugin, event: String, key: String): Boolean {
    val manifest = plugin.manifest
    val pin = plugin.sourcePin
    return event == "interval" && plugin.requestedOn && manifest.id == MIUI_RETENTION_ID &&
        manifest.backend == "root" && manifest.runtime == "shell" && manifest.session == null &&
        manifest.triggers.packageChanges && manifest.hooks.run == "hook.sh" &&
        (plugin.isReviewedLocalMiui() || pin != null && pin.repository.equals(PluginCatalog.DEFAULT_CATALOG.url, ignoreCase = true) &&
        pin.manifestPath == "plugins/$MIUI_RETENTION_ID/plugin.json" &&
        pin.sha256.equals(MIUI_INVENTORY_PACKAGE, ignoreCase = true)) &&
        (isPackageRefresh(key, plugin.installationId) || isScheduledRefresh(key, plugin.installationId, event))
}

/** Only a completed, untruncated transcript collected through EOF is passed from the challenged dispatch. */
internal fun verifiedMiuiInventoryDeferral(output: PluginOutput, challenge: String, generation: String): Boolean {
    if (output.code != MIUI_INVENTORY_EXIT || output.bytes.size >= PluginProcess.LOG_LIMIT) return false
    val text = output.text
    if (!text.endsWith('\n')) return false
    val lines = text.dropLast(1).split('\n')
    val boot = bootLine.matchEntire(lines.first()) ?: return false
    val proof = deferredLine.matchEntire(lines.last()) ?: return false
    return boot.groupValues[1] == challenge && proof.groupValues[1] == challenge &&
        proof.groupValues[2] == generation && proof.groupValues[3] == boot.groupValues[2] &&
        lines.count { it.startsWith("INJECTOR_REFRESH_BOOT") } == 1 &&
        lines.count { it.startsWith("MIUI_INVENTORY_DEFERRED") } == 1
}
