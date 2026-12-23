package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalChildEnvironmentTest {
    private val environment = mapOf(
        "PYTHONPATH" to "/app/embedded/modules",
        "PYTHONHOME" to "/app/embedded",
        "PATH" to "/external/bin:/system/bin",
        "HOME" to "/external/home",
        "LD_LIBRARY_PATH" to "/external/lib",
        "LD_PRELOAD" to "/external/lib/preload.so",
        "PYTHONUSERBASE" to "/external/python",
        "UNCHANGED" to "fixture",
    )

    @Test fun appChildrenLoseOnlyEmbeddedPythonLookupVariables() {
        val child = fakeChild()
        child.externalChildEnvironment()
        assertEquals(environment - setOf("PYTHONPATH", "PYTHONHOME"), child.environment())
    }

    @Test fun brokerChildrenKeepTheirOriginalEnvironment() {
        val child = fakeChild()
        child.externalChildEnvironment(appOrigin = false)
        assertEquals(environment, child.environment())
    }

    private fun fakeChild() = ProcessBuilder("fixture").apply {
        environment().clear()
        environment().putAll(this@ExternalChildEnvironmentTest.environment)
    }
}
