package app.smallthingz.injector

internal data class SensorDeclaredFeature(val name: String, val required: Boolean)
internal data class SensorDeclaredPermission(val name: String, val granted: Boolean?)

/** Exact permissions relevant to sensor access; other health data permissions are not raw sensors.
 * Android 16 sensor permission migration: https://developer.android.com/about/versions/16/behavior-changes-16#health-fitness
 */
internal val sensorApplicationPermissionLabels = mapOf(
    "android.permission.HIGH_SAMPLING_RATE_SENSORS" to "High-rate motion sampling",
    "android.permission.ACTIVITY_RECOGNITION" to "Step detection/activity recognition",
    "android.permission.BODY_SENSORS" to "Body/heart-rate sensors",
    "android.permission.BODY_SENSORS_BACKGROUND" to "Body sensors in the background",
    "android.permission.health.READ_HEART_RATE" to "Heart rate",
    "android.permission.health.READ_OXYGEN_SATURATION" to "Blood oxygen",
    "android.permission.health.READ_SKIN_TEMPERATURE" to "Skin temperature",
    "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" to "Health data in the background",
)

private val sensorApplicationFeatureLabels = mapOf(
    "android.hardware.sensor.accelerometer" to "Accelerometer",
    "android.hardware.sensor.gyroscope" to "Gyroscope",
    "android.hardware.sensor.stepcounter" to "Step counting",
    "android.hardware.sensor.stepdetector" to "Step detection",
    "android.hardware.sensor.heartrate" to "Heart-rate sensor",
    "android.hardware.sensor.heartrate.ecg" to "Heart-rate ECG",
    "android.hardware.sensor.compass" to "Compass",
    "android.hardware.sensor.barometer" to "Barometer",
    "android.hardware.sensor.light" to "Light sensor",
    "android.hardware.sensor.proximity" to "Proximity sensor",
    "android.hardware.sensor.ambient_temperature" to "Ambient temperature",
    "android.hardware.sensor.relative_humidity" to "Humidity",
    "android.hardware.sensor.hifi_sensors" to "High-fidelity sensors",
    "android.hardware.sensor.hinge_angle" to "Hinge angle",
)

/** Permission flags are a snapshot of grants, not evidence that a sensor is actively used. */
internal data class SensorApplicationDeclarations(
    val permissions: List<SensorDeclaredPermission>,
    val features: List<SensorDeclaredFeature>,
    val truncated: Boolean = false,
)

internal data class SensorApplicationDetailsSection(val title: String, val text: String)

internal fun sensorApplicationEvidence(evidence: SensorEvidence): String = when (evidence) {
    SensorEvidence.OBSERVED -> "Previously observed sensor use; exact sensor types are unknown."
    SensorEvidence.DECLARED -> "Sensor permissions or features declared; actual use is unknown."
    SensorEvidence.CODE -> "Sensor API detected; exact sensor types are unknown."
    SensorEvidence.NONE -> "No sensor evidence found; sensor access is still possible."
    SensorEvidence.UNKNOWN -> "Sensor check incomplete; actual use is unknown."
}

internal fun sensorApplicationDeclarationSections(value: SensorApplicationDeclarations): List<SensorApplicationDetailsSection> = listOf(
    SensorApplicationDetailsSection("Sensor permissions", buildString {
        append(value.permissions.distinctBy { it.name }.sortedBy { it.name }.joinToString("\n") {
            val label = sensorApplicationPermissionLabels[it.name] ?: it.name
            val grant = when (it.granted) { true -> "Granted"; false -> "Requested, not granted"; null -> "Requested; grant status unavailable" }
            "$label — $grant"
        }.ifEmpty { if (value.truncated) "None in the inspected declarations." else "None requested." })
        append("\n\nOrdinary accelerometer/gyroscope access needs no permission.")
        if (value.permissions.any { it.name == "android.permission.ACTIVITY_RECOGNITION" })
            append("\nActivity recognition can also use access outside this blocker's scope.")
    }),
    SensorApplicationDetailsSection("Declared sensor features", value.features.distinctBy { it.name }.sortedBy { it.name }
        .joinToString("\n") { "${sensorApplicationFeatureLabels[it.name] ?: it.name} (${if (it.required) "required" else "optional"})" }
        .ifEmpty { if (value.truncated) "None in the inspected declarations." else "None declared." }),
) + if (value.truncated) listOf(SensorApplicationDetailsSection("Partial details", "This app declares too many items to show them all.")) else emptyList()

internal const val SENSOR_APPLICATION_BLOCKING_SCOPE =
    "Blocking covers raw sensors. Camera and microphone access are unchanged."
