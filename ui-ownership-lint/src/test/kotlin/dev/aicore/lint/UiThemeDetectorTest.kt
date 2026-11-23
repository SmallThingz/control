package dev.aicore.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import org.junit.Test

class UiThemeDetectorTest : LintDetectorTest() {
    override fun getDetector() = UiThemeDetector()
    override fun getIssues() = listOf(UiThemeDetector.ISSUE)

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
