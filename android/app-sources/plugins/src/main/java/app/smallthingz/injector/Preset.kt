package app.smallthingz.injector

import org.json.JSONObject
import org.json.JSONTokener
import java.io.InputStream

internal fun readPreset(input: InputStream): Map<Tweak, String> {
    val bytes = ByteArray(4097)
    var size = 0
    while (size < bytes.size) {
        val count = input.read(bytes, size, bytes.size - size)
        if (count == -1) break
        require(count > 0) { "The preset could not be read." }
        size += count
    }
    require(size < bytes.size) { "Presets must be 4 KB or smaller." }
    val parser = JSONTokener(String(bytes, 0, size, Charsets.UTF_8))
    val objectValue = parser.nextValue()
    require(objectValue is JSONObject && parser.nextClean() == '\u0000') { "Use a single JSON object for a preset." }
    val entries = objectValue.keys().asSequence().toSet()
    require(entries.isNotEmpty() && entries.all { it == "screen_timeout_seconds" || it == "haptics" }) {
        "A preset may contain only screen_timeout_seconds and haptics."
    }
    return buildMap {
        if ("screen_timeout_seconds" in entries) {
            val seconds = objectValue.get("screen_timeout_seconds")
            require(seconds is Int && seconds in 15..600) { "Use a timeout from 15 to 600 seconds." }
            put(Tweak.Timeout, (seconds * 1000).toString())
        }
        if ("haptics" in entries) {
            val haptics = objectValue.get("haptics")
            require(haptics is Boolean) { "Use true or false for haptics." }
            put(Tweak.Haptics, if (haptics) "1" else "0")
        }
    }
}
