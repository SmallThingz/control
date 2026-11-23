package dev.aicore.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import org.junit.Test

class UiThemeDetectorTest : LintDetectorTest() {
    override fun getDetector() = UiThemeDetector()
    override fun getIssues() = listOf(UiThemeDetector.ISSUE)

    @Test fun testChangingLocalResourceInvalidatesExistingBaseline() {
        val id = occurrenceId("8dp")
        val baseline = xml("lint-baseline.xml", """
            <issues format="6" by="lint">
                <issue id="ControlUiTheme" message="Move local dimen resource row_gap to its library-owned component [$id]">
                    <location file="res/values/layout.xml" />
                </issue>
            </issues>
        """.trimIndent())
        for ((value, errors) in listOf("8dp" to 0, "24dp" to 1)) {
            lint().files(xml("res/values/layout.xml", """
                <resources><dimen name="row_gap">$value</dimen></resources>
            """.trimIndent())).baseline(baseline).run().expectErrorCount(errors)
        }
    }

    @Test fun testLocalHostColorFails() {
        lint().files(xml("res/values/themes.xml", """
            <resources>
                <style name="AppHost">
                    <item name="android:colorAccent">#335599</item>
                </style>
            </resources>
        """).indented()).run().expectErrorCount(1)
    }

    @Test fun testSemanticThemeAndWindowLifecycleFlagsPass() {
        lint().files(xml("res/values/themes.xml", """
            <resources>
                <style name="AppHost" parent="android:style/Theme.Material">
                    <item name="android:windowDisablePreview">true</item>
                </style>
                <string name="control_content">Browser</string>
            </resources>
        """).indented()).run().expectClean()
    }
}
