package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class SensorApplicationDetailsContentTest {
    @Test fun friendlyLabelsRetainGrantAndFeatureDistinctions() {
        val result = sensorApplicationDeclarationSections(SensorApplicationDeclarations(
            listOf(SensorDeclaredPermission("android.permission.BODY_SENSORS", false),
                SensorDeclaredPermission("android.permission.BODY_SENSORS", false),
                SensorDeclaredPermission("android.permission.HIGH_SAMPLING_RATE_SENSORS", true),
                SensorDeclaredPermission("android.permission.health.READ_HEART_RATE", null)),
            listOf(SensorDeclaredFeature("android.hardware.sensor.heartrate", false),
                SensorDeclaredFeature("android.hardware.sensor.accelerometer", true)),
        ))
        assertEquals(2, result.size)
        assertEquals(1, Regex("Body/heart-rate sensors").findAll(result[0].text).count())
        assertTrue(result[0].text.contains("Body/heart-rate sensors — Requested, not granted"))
        assertTrue(result[0].text.contains("High-rate motion sampling — Granted"))
        assertTrue(result[0].text.contains("Heart rate — Requested; grant status unavailable"))
        assertEquals("Accelerometer (required)\nHeart-rate sensor (optional)", result[1].text)
        assertFalse(result.any { it.text.contains("active sensor use") })
    }

    @Test fun permissionlessMotionAndEmptyDeclarationsDoNotClaimNoAccess() {
        val result = sensorApplicationDeclarationSections(SensorApplicationDeclarations(emptyList(), emptyList()))
        assertTrue(result[0].text.startsWith("None requested."))
        assertTrue(result[0].text.contains("Ordinary accelerometer/gyroscope access needs no permission."))
        assertEquals("None declared.", result[1].text)
    }

    @Test fun genericApiEvidenceNeverInventsExactSensors() {
        val text = sensorApplicationEvidence(SensorEvidence.CODE)
        assertEquals("Sensor API detected; exact sensor types are unknown.", text)
        for (type in listOf("accelerometer", "gyroscope", "proximity", "heart rate")) assertFalse(text.contains(type, true))
    }

    @Test fun observationsAreHistoricalAndDeclarationsAreNotObservations() {
        assertEquals("Previously observed sensor use; exact sensor types are unknown.", sensorApplicationEvidence(SensorEvidence.OBSERVED))
        assertEquals("Sensor permissions or features declared; actual use is unknown.", sensorApplicationEvidence(SensorEvidence.DECLARED))
    }

    @Test fun partialDeclarationsAndUnknownEvidenceDoNotClaimAbsence() {
        val sections = sensorApplicationDeclarationSections(SensorApplicationDeclarations(emptyList(), emptyList(), true))
        assertTrue(sections.take(2).all { it.text.startsWith("None in the inspected declarations.") })
        assertEquals("Partial details", sections.last().title)
        assertTrue(sensorApplicationEvidence(SensorEvidence.UNKNOWN).contains("actual use is unknown"))
        assertTrue(sensorApplicationEvidence(SensorEvidence.NONE).contains("sensor access is still possible"))
    }

    @Test fun scopeSeparatesCameraMicrophoneAndActivityRecognition() {
        assertEquals("Blocking covers raw sensors. Camera and microphone access are unchanged.", SENSOR_APPLICATION_BLOCKING_SCOPE)
        val sections = sensorApplicationDeclarationSections(SensorApplicationDeclarations(
            listOf(SensorDeclaredPermission("android.permission.ACTIVITY_RECOGNITION", true)), emptyList()))
        assertTrue(sections[0].text.contains("Step detection/activity recognition — Granted"))
        assertTrue(sections[0].text.contains("outside this blocker's scope"))
    }

    @Test fun android16SensorPermissionsAreExactAndDoNotIncludeHistoricalHealthData() {
        for (permission in listOf("READ_HEART_RATE", "READ_OXYGEN_SATURATION", "READ_SKIN_TEMPERATURE", "READ_HEALTH_DATA_IN_BACKGROUND"))
            assertTrue(sensorApplicationPermissionLabels.containsKey("android.permission.health.$permission"))
        assertFalse(sensorApplicationPermissionLabels.containsKey("android.permission.health.READ_HEALTH_DATA_HISTORY"))
        assertFalse(sensorApplicationPermissionLabels.containsKey("android.permission.health.READ_STEPS"))
    }
}
