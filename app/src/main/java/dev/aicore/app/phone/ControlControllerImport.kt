package dev.aicore.app.phone

import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

internal fun readControlControllerImport(input: InputStream): String {
    val document = readControlBytes(input, 64 * 1024)
    try {
        val json = if (document.size >= 4 && document[0] == 'P'.code.toByte() && document[1] == 'K'.code.toByte()) {
            readControllerZip(document)
        } else document
        try {
            require(json.size <= maxControllerJsonBytes)
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return JsonReader(InputStreamReader(ByteArrayInputStream(json), decoder)).use(::readControllerJson)
        } finally {
            json.fill(0)
        }
    } finally {
        document.fill(0)
    }
}

internal fun readControllerZip(document: ByteArray): ByteArray {
    // A local ZIP entry can format and inflate successfully even when the archive was cut short.
    val end = (document.size - 22 downTo 0).firstOrNull { index ->
        document[index] == 0x50.toByte() && document[index + 1] == 0x4b.toByte() &&
            document[index + 2] == 0x05.toByte() && document[index + 3] == 0x06.toByte() &&
            index + 22 + zipShort(document, index + 20) == document.size
    } ?: throw IllegalArgumentException("Incomplete ZIP archive")
    require(zipShort(document, end + 4) == 0 && zipShort(document, end + 6) == 0)
    require(zipShort(document, end + 8) == 1 && zipShort(document, end + 10) == 1)
    val centralSize = zipInt(document, end + 12)
    val centralStart = zipInt(document, end + 16)
    require(centralStart > 0 && centralSize >= 46 && centralStart.toLong() + centralSize == end.toLong())
    require(zipInt(document, centralStart) == 0x02014b50)
    val nameSize = zipShort(document, centralStart + 28)
    val extraSize = zipShort(document, centralStart + 30)
    val commentSize = zipShort(document, centralStart + 32)
    require(46 + nameSize + extraSize + commentSize == centralSize)
    require(zipShort(document, centralStart + 34) == 0 && zipInt(document, centralStart + 42) == 0)
    val centralName = String(document, centralStart + 46, nameSize, Charsets.US_ASCII)
    return ZipInputStream(ByteArrayInputStream(document)).use { zip ->
        val entry = requireNotNull(zip.nextEntry)
        require(!entry.isDirectory && entry.name == centralName && entry.name in controllerZipEntries)
        require(entry.method == zipShort(document, centralStart + 10))
        val bytes = readControlBytes(zip, maxControllerJsonBytes)
        try {
            require(entry.crc == (zipInt(document, centralStart + 16).toLong() and 0xffffffffL))
            require(entry.compressedSize == zipInt(document, centralStart + 20).toLong())
            require(bytes.size == zipInt(document, centralStart + 24))
            require(zip.nextEntry == null)
            bytes
        } catch (failure: Exception) {
            bytes.fill(0)
            throw failure
        }
    }
}

private const val maxControllerJsonBytes = 32 * 1024
private val controllerZipEntries = setOf("controller.json", "app-settings.json")
private val settingsOnlyFields = setOf("theme", "selectedTargets", "rootSelected", "backgroundAvailability",
    "controllerForgotten", "tunnelProvider", "browserBlockAds", "chatgpt", "cloudflareToken")
private val tokenPattern = Regex("[0-9a-f]{64}")

private fun readControllerJson(reader: JsonReader): String = with(reader) {
    isLenient = false
    var version: Int? = null
    var saved: String? = null
    var prepared: String? = null
    val direct = ControllerFields()
    val seen = mutableSetOf<String>()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        require(seen.add(name))
        when (name) {
            "schemaVersion" -> {
                require(peek() == JsonToken.NUMBER && nextString() == "1")
                version = 1
            }
            "controller" -> saved = ControllerFields().read(this)
            "preparedControllerBearer" -> prepared = bearer()
            in settingsOnlyFields -> skipValue()
            else -> require(direct.readField(this, name))
        }
    }
    endObject()
    require(version == 1 && peek() == JsonToken.END_DOCUMENT)
    if (direct.present) {
        require(saved == null && prepared == null && seen.none { it in settingsOnlyFields })
        direct.validate()
    } else requireNotNull(prepared ?: saved)
}

private class ControllerFields {
    var present = false
        private set
    private var id: String? = null
    private var label: String? = null
    private var kind: String? = null
    private var bearer: String? = null

    fun read(reader: JsonReader): String = with(reader) {
        val seen = mutableSetOf<String>()
        beginObject()
        while (hasNext()) {
            val name = nextName()
            require(seen.add(name) && readField(this, name))
        }
        endObject()
        validate()
    }

    fun readField(reader: JsonReader, name: String): Boolean = with(reader) {
        when (name) {
            "id" -> id = strictString()
            "label" -> label = strictString()
            "kind" -> kind = strictString()
            "origin" -> {
                require(peek() == JsonToken.NULL)
                nextNull()
            }
            "bearer" -> bearer = bearer()
            else -> return false
        }
        present = true
        true
    }

    fun validate(): String {
        require(kind == RememberedControllerKind.ON_DEVICE_MCP.name)
        RememberedControllerProfile(id ?: "00000000-0000-0000-0000-000000000000", label ?: "On-device MCP",
            RememberedControllerKind.ON_DEVICE_MCP, null)
        return requireNotNull(bearer)
    }
}

private fun JsonReader.strictString(): String {
    require(peek() == JsonToken.STRING)
    return nextString()
}

private fun JsonReader.bearer(): String = strictString().also { require(tokenPattern.matches(it)) }

private fun zipShort(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

private fun zipInt(bytes: ByteArray, offset: Int): Int =
    zipShort(bytes, offset) or (zipShort(bytes, offset + 2) shl 16)
