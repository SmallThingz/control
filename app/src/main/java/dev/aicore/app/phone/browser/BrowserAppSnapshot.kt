package dev.aicore.app.phone.browser

import java.security.MessageDigest

internal class BrowserAppAsset(val mime: String, bytes: ByteArray) {
    private val content = bytes.copyOf()
    fun open() = content.inputStream()
    fun hashInto(digest: MessageDigest) = digest.field(content)
}

private fun MessageDigest.field(bytes: ByteArray) {
    update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
    update(bytes)
}

internal class BrowserAppSnapshot(val app: BrowserApp) {
    /** The failed snapshot can survive recreation without putting HTML in saved state. */
    val revision: String = with(MessageDigest.getInstance("SHA-256")) {
        update(app.originId.toByteArray(Charsets.US_ASCII))
        field(app.html.toByteArray())
        app.drawing?.let { field("drawing".toByteArray()); field(it.toByteArray()) }
        field((app.backendPort ?: 0).toString().toByteArray())
        app.startScript?.let { field(it.toByteArray()) }
        for ((path, asset) in app.assets.toSortedMap()) {
            field(path.toByteArray())
            asset.hashInto(this)
        }
        if (app.bootAutostart) field("boot".toByteArray())
        digest().joinToString("") { "%02x".format(it) }
    }
}

internal enum class BrowserAppResolution { RETURN_TO_LIST, KEEP_VIEW, WAIT_FOR_RETRY, LOAD }

internal fun resolveBrowserApp(
    expectedOrigin: String?,
    displayed: BrowserAppSnapshot?,
    failedRevision: String?,
    current: BrowserAppSnapshot?,
): BrowserAppResolution = when {
    current == null || (expectedOrigin != null && current.app.originId != expectedOrigin) ->
        BrowserAppResolution.RETURN_TO_LIST
    failedRevision == current.revision -> BrowserAppResolution.WAIT_FOR_RETRY
    displayed?.revision == current.revision -> BrowserAppResolution.KEEP_VIEW
    else -> BrowserAppResolution.LOAD
}
