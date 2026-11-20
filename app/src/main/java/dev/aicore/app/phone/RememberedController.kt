package dev.aicore.app.phone

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.URI
import java.util.UUID

internal enum class RememberedControllerKind(val recordValue: Int) {
    ON_DEVICE_MCP(1),
    EXISTING_BRIDGE_PAIRING(2),
}

/** This is the metadata shown before a local Start. It contains no bearer. */
internal data class RememberedControllerProfile(
    val id: String,
    val label: String,
    val kind: RememberedControllerKind,
    val origin: String?,
) {
    init {
        require(UUID.fromString(id).toString() == id)
        require(label.length in 1..64 && label == label.trim() && label.none {
            it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it == '\u2028' || it == '\u2029'
        })
        when (kind) {
            RememberedControllerKind.ON_DEVICE_MCP -> require(origin == null)
            RememberedControllerKind.EXISTING_BRIDGE_PAIRING -> validateBridgeOrigin(requireNotNull(origin))
        }
    }
}

internal class RememberedControllerCredentials(val profile: RememberedControllerProfile, val bearer: String) {
    override fun toString() = "RememberedControllerCredentials"
}

internal sealed interface RememberedControllerRead<out T> {
    data class Ready<T>(val value: T) : RememberedControllerRead<T>
    data object Missing : RememberedControllerRead<Nothing>
    data object Unavailable : RememberedControllerRead<Nothing>
    data object Changed : RememberedControllerRead<Nothing>
    data object Cancelled : RememberedControllerRead<Nothing>
}

private fun validateBridgeOrigin(origin: String) {
    require(origin.length in 1..512 && origin == origin.trim())
    val uri = URI(origin)
    val loopback = uri.scheme == "http" && uri.host in setOf("127.0.0.1", "[::1]")
    require(uri.host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
        uri.rawPath.orEmpty() in setOf("", "/") && (uri.scheme == "https" || loopback) &&
        (uri.port == -1 || uri.port in 1..65535))
}

/** Versionless record stored in control's private device-protected directory. */
internal class RememberedControllerRecord private constructor(
    val profile: RememberedControllerProfile,
    private val bearer: String,
) {
    fun loadForStart(expected: RememberedControllerProfile, admitted: () -> Boolean): RememberedControllerRead<RememberedControllerCredentials> {
        if (!admitted()) return RememberedControllerRead.Cancelled
        if (profile != expected) return RememberedControllerRead.Changed
        return RememberedControllerRead.Ready(RememberedControllerCredentials(profile, bearer))
    }

    companion object {
        private val token = Regex("[0-9a-f]{64}")

        fun encode(profile: RememberedControllerProfile, bearer: String): ByteArray {
            require(token.matches(bearer))
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeByte(profile.kind.recordValue)
                output.writeUTF(profile.id)
                output.writeUTF(profile.label)
                output.writeUTF(profile.origin.orEmpty())
                output.writeUTF(bearer)
            }
            return bytes.toByteArray().also { require(it.size <= 1024) }
        }

        fun read(input: InputStream): RememberedControllerRecord {
            val data = DataInputStream(input)
            val kindValue = data.readUnsignedByte()
            val kind = requireNotNull(RememberedControllerKind.entries.firstOrNull { it.recordValue == kindValue })
            val profile = RememberedControllerProfile(data.readUTF(), data.readUTF(), kind, data.readUTF().ifEmpty { null })
            val bearer = data.readUTF()
            require(token.matches(bearer) && data.read() == -1)
            return RememberedControllerRecord(profile, bearer)
        }
    }
}
