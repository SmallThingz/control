package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.URI
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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

/** A bounded record. The preview metadata is authenticated together with the encrypted bearer. */
internal class RememberedControllerRecord private constructor(
    val profile: RememberedControllerProfile,
    private val header: ByteArray,
    private val iv: ByteArray,
    private val ciphertext: ByteArray,
) {
    fun loadForStart(
        expected: RememberedControllerProfile, admitted: () -> Boolean, key: () -> SecretKey,
    ): RememberedControllerRead<RememberedControllerCredentials> {
        if (!admitted()) return RememberedControllerRead.Cancelled
        if (profile != expected) return RememberedControllerRead.Changed
        return try {
            val secret = key()
            if (!admitted()) return RememberedControllerRead.Cancelled
            val plaintext = decrypt(secret)
            try {
                if (!admitted()) RememberedControllerRead.Cancelled
                else RememberedControllerRead.Ready(RememberedControllerCredentials(profile, plaintext.toString(Charsets.US_ASCII)))
            } finally { plaintext.fill(0) }
        } catch (_: Exception) {
            RememberedControllerRead.Unavailable
        }
    }

    private fun decrypt(key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(tagBytes * 8, iv))
        cipher.updateAAD(header)
        val plaintext = cipher.doFinal(ciphertext)
        if (plaintext.size != bearerBytes || plaintext.any { it.toInt().toChar() !in hexDigits }) {
            plaintext.fill(0)
            throw IllegalArgumentException("Invalid remembered bearer")
        }
        return plaintext
    }

    companion object {
        private const val magic = 0x52435031
        private const val maxHeaderBytes = 1024
        private const val ivBytes = 12
        private const val tagBytes = 16
        private const val bearerBytes = 64
        private const val transformation = "AES/GCM/NoPadding"
        private const val hexDigits = "0123456789abcdef"

        fun isBearer(value: String) = value.length == bearerBytes && value.all { it in hexDigits }

        fun encrypt(profile: RememberedControllerProfile, bearer: String, key: SecretKey): ByteArray {
            require(isBearer(bearer))
            val header = ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).use { output ->
                    output.writeInt(magic)
                    output.writeByte(profile.kind.recordValue)
                    output.writeUTF(profile.id)
                    output.writeUTF(profile.label)
                    output.writeUTF(profile.origin.orEmpty())
                }
            }.toByteArray()
            require(header.size <= maxHeaderBytes)
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(header)
            val plaintext = bearer.toByteArray(Charsets.US_ASCII)
            val ciphertext = try { cipher.doFinal(plaintext) } finally { plaintext.fill(0) }
            val iv = cipher.iv
            require(iv.size == ivBytes && ciphertext.size == bearerBytes + tagBytes)
            return ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).use { output ->
                    output.writeShort(header.size)
                    output.write(header)
                    output.write(iv)
                    output.write(ciphertext)
                }
            }.toByteArray()
        }

        fun read(input: InputStream): RememberedControllerRecord {
            val data = DataInputStream(input)
            val size = data.readUnsignedShort()
            require(size in 1..maxHeaderBytes)
            val header = ByteArray(size).also(data::readFully)
            val iv = ByteArray(ivBytes).also(data::readFully)
            val ciphertext = ByteArray(bearerBytes + tagBytes).also(data::readFully)
            require(data.read() == -1)
            val profile = DataInputStream(ByteArrayInputStream(header)).use { fields ->
                require(fields.readInt() == magic)
                val kindValue = fields.readUnsignedByte()
                val kind = RememberedControllerKind.entries.firstOrNull { it.recordValue == kindValue }
                    ?: throw IllegalArgumentException("Invalid remembered controller type")
                val id = fields.readUTF()
                val label = fields.readUTF()
                val origin = fields.readUTF().ifEmpty { null }
                require(fields.read() == -1)
                RememberedControllerProfile(id, label, kind, origin)
            }
            return RememberedControllerRecord(profile, header, iv, ciphertext)
        }
    }
}
