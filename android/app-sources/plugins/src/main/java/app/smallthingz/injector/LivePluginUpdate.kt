package app.smallthingz.injector

/** Both packages share the reviewed installation's state and execution grant. */
internal data class LivePluginUpdate(
    val token: String, val id: String, val before: String, val after: String,
    val state: String, val approval: String, val oldPin: GithubReleasePin, val newPin: GithubReleasePin,
) {
    val key get() = "@update/$token"
}

internal fun requireLiveUpdate(old: InstalledPlugin, next: InstalledPlugin) {
    val current = old.manifest
    val proposed = next.manifest
    check(old.enabled && current.runtime == "shell" && current.session == null) {
        "Live update requires an enabled sessionless shell plugin."
    }
    if (current.triggers != PluginTriggers(false, null, false)) {
        check(current.triggers == proposed.triggers && current.hooks == proposed.hooks &&
            current.liveUpdate?.inspect == proposed.liveUpdate?.inspect) {
            "Live update must preserve the existing schedule and execution hooks."
        }
    }
    val source = requireNotNull(old.sourcePin) { "Live update requires a verified installed package." }
    val pin = requireNotNull(next.sourcePin)
    val update = requireNotNull(proposed.liveUpdate) { "Package does not declare a live update." }
    check(current.id == proposed.id && next.installationId != old.installationId &&
        old.stateDirectory == next.stateDirectory && old.approvalId == next.approvalId)
    val scheduled = proposed.triggers.boot || proposed.triggers.intervalMinutes != null
    val run = proposed.hooks.run
    check(!proposed.triggers.waitForRoot && (!scheduled || run != null) &&
        (run == current.hooks.run || (current.hooks.run == null && scheduled && run == proposed.hooks.configure))) {
        "Live update may add a Run hook only for the reviewed refresh schedule."
    }
    check(current.backend == "root" && proposed.backend == current.backend && proposed.runtime == current.runtime &&
        proposed.session == null && proposed.quickSettings == current.quickSettings &&
        current.hooks.enable != null && current.hooks.disable != null && proposed.hooks.configure != null &&
        proposed.hooks.copy(run = current.hooks.run, configure = current.hooks.configure) == current.hooks) {
        "Live update changes execution authority."
    }
    check(source.repository == pin.repository && source.manifestPath == pin.manifestPath && source.asset == pin.asset &&
        source.sha256.equals(update.fromSha256, ignoreCase = true) && !source.sha256.equals(pin.sha256, ignoreCase = true)) {
        "Live update does not match the installed package pin."
    }
}

internal fun requireRepairHandoff(old: InstalledPlugin, next: InstalledPlugin) {
    val inspect = old.manifest.liveUpdate?.inspect
    check(old.refreshSuppressed && inspect != null && inspect == next.manifest.liveUpdate?.inspect &&
        old.manifest.hooks == next.manifest.hooks && old.manifest.triggers == next.manifest.triggers) {
        "Recovery handoff requires the stopped predecessor and unchanged lifecycle hooks."
    }
}

/** Only a fresh Configure needs active intent. Already-dispatched updates must still be inspected. */
internal fun requireLiveConfigureIntent(old: InstalledPlugin) {
    check(old.requestedOn) {
        "Automatic refresh is stopped. Confirm controller restoration before applying a live update."
    }
}

/** A missing or malformed reply can never authorize publishing a different package. */
internal fun liveUpdateProof(output: PluginOutput, token: String): String? = when {
    output.code != 0 -> null
    output.text == "PREVIOUS $token\n" -> "PREVIOUS"
    output.text == "APPLIED $token\n" -> "APPLIED"
    else -> null
}

/** Only inspection and local publication can run during recovery, under the same installation claim. */
internal fun resolveLiveUpdate(store: PluginStore, update: LivePluginUpdate, ensureInterval: (InstalledPlugin) -> Unit,
                              publish: (LivePluginUpdate) -> InstalledPlugin = store::commitLive,
                              inspect: (InstalledPlugin) -> PluginOutput): InstalledPlugin {
    val (old, next) = store.liveObjects(update)
    // This exact pointer can only have been published after APPLIED. A scheduling/receipt retry
    // across reboot does not need another controller proof from the previous boot.
    if (store.get(update.id)?.installationId == update.after) {
        if (next.manifest.triggers.intervalMinutes != null) ensureInterval(next)
        return next
    }
    return when (liveUpdateProof(inspect(next), update.token)) {
        "PREVIOUS" -> {
            check(store.get(update.id)?.installationId == update.before) { "Published installation differs from readback." }
            old
        }
        "APPLIED" -> publish(update).also { published ->
            if (published.manifest.triggers.intervalMinutes != null) ensureInterval(published)
        }
        else -> error("Live update outcome is unconfirmed.")
    }
}
