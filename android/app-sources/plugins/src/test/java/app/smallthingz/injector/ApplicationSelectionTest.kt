package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class ApplicationSelectionTest {
    @Test fun packageSelectionRejectsCommandsDuplicatesAndComponents() {
        assertTrue(ApplicationSelection.valid(""))
        assertTrue(ApplicationSelection.valid("android,com.example.one"))
        for (value in listOf("com.a,com.a", "com.a/.Main", "com.a;id", "com.a\n", ",com.a", "com.a,")) {
            assertFalse(value, ApplicationSelection.valid(value))
        }
    }
    @Test fun sharedUidSelectionIsAtomic() {
        val siblings = setOf("com.a", "com.b")
        assertEquals(setOf("com.a", "com.b", "com.other"),
            ApplicationSelection.toggle(setOf("com.other"), siblings))
        assertEquals(setOf("com.other"),
            ApplicationSelection.toggle(setOf("com.a", "com.other"), siblings))
    }
    @Test fun cameraAndMicrophoneAreNotSensorEvidence() {
        assertFalse(SensorAppEvidence.declared(
            listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"),
            listOf("android.hardware.camera", "android.hardware.microphone")))
        assertTrue(SensorAppEvidence.declared(emptyList(), listOf("android.hardware.sensor.gyroscope")))
        assertTrue(SensorAppEvidence.declared(listOf("android.permission.HIGH_SAMPLING_RATE_SENSORS"), emptyList()))
    }
    @Test fun codeScanFindsSignaturesAcrossChunkBoundaries() {
        val input = ByteArray(32760) + "Landroid/hardware/SensorManager;".toByteArray()
        assertTrue(SensorAppEvidence.scan(ByteArrayInputStream(input), input.size.toLong()).first)
        assertFalse(SensorAppEvidence.scan(ByteArrayInputStream("android.hardware.Camera".toByteArray()), 100).first)
        assertFalse(SensorAppEvidence.scan(ByteArrayInputStream(input), 100).first)
    }
    @Test fun observationsUseUidNotAttributionClassName() {
        assertEquals(setOf(10123, 10124), SensorAppEvidence.observedUids(
            "uid=10123 package: android.view.OrientationEventListener\nuid: 10124\nuid=1000"))
    }
}
