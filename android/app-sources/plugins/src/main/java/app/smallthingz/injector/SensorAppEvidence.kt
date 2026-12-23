package app.smallthingz.injector

import java.io.InputStream
import java.util.zip.ZipFile

internal enum class SensorEvidence { OBSERVED, DECLARED, CODE, NONE, UNKNOWN }

/** Evidence is deliberately not called permission: most motion sensors require no permission. */
internal object SensorAppEvidence {
    private val sensorPermissions = setOf(
        "android.permission.HIGH_SAMPLING_RATE_SENSORS",
        "android.permission.ACTIVITY_RECOGNITION",
        "android.permission.BODY_SENSORS",
        "android.permission.BODY_SENSORS_BACKGROUND",
    )
    private val patterns = listOf(
        "Landroid/hardware/SensorManager;",
        "Landroid/hardware/SensorEventListener;",
        "Landroid/hardware/SensorDirectChannel;",
        "ASensorManager_getInstance",
        "ASensorEventQueue_enableSensor",
        "ASensorManager_createEventQueue",
    ).map { it.toByteArray(Charsets.US_ASCII) }
    private val maxPattern = patterns.maxOf { it.size }
    const val MAX_SCAN_BYTES = 64L * 1024 * 1024

    fun declared(permissions: Collection<String>, features: Collection<String>) =
        permissions.any(sensorPermissions::contains) ||
            features.any { it.startsWith("android.hardware.sensor.") }

    /** Streaming overlap handles signatures split across reads without retaining APK contents. */
    fun scan(input: InputStream, budget: Long): Pair<Boolean, Long> {
        require(budget >= 0)
        val buffer = ByteArray(32768 + maxPattern)
        var retained = 0
        var total = 0L
        while (total < budget) {
            val count = input.read(buffer, retained, minOf(32768L, budget - total).toInt())
            if (count < 0) return false to total
            if (count == 0) continue
            total += count
            val length = retained + count
            val text = String(buffer, 0, length, Charsets.ISO_8859_1)
            if (patterns.any { text.contains(String(it, Charsets.US_ASCII)) }) return true to total
            retained = minOf(maxPattern - 1, length)
            buffer.copyInto(buffer, 0, length - retained, length)
        }
        return false to total
    }

    fun apk(paths: List<String>): SensorEvidence {
        var remaining = MAX_SCAN_BYTES
        var complete = true
        return try {
            for (path in paths) {
                ZipFile(path).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val relevant = entry.name.matches(Regex("classes[0-9]*\\.dex")) ||
                            (entry.name.startsWith("lib/") && entry.name.endsWith(".so"))
                        if (!relevant || entry.isDirectory) continue
                        if (entry.size < 0 || entry.size > remaining) {
                            complete = false
                        }
                        if (remaining <= 0) return SensorEvidence.UNKNOWN
                        val (found, read) = zip.getInputStream(entry).use { scan(it, remaining) }
                        remaining -= read
                        if (found) return SensorEvidence.CODE
                    }
                }
            }
            if (complete) SensorEvidence.NONE else SensorEvidence.UNKNOWN
        } catch (_: java.io.IOException) {
            SensorEvidence.UNKNOWN
        } catch (_: SecurityException) {
            SensorEvidence.UNKNOWN
        }
    }

    fun observedUids(dump: String): Set<Int> = Regex("\\buid[=:]\\s*(\\d+)\\b")
        .findAll(dump).mapNotNull { it.groupValues[1].toIntOrNull() }
        .filter { it >= 10000 }.toSet()
}
