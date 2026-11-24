package dev.aicore.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import org.junit.Test

class UiThemeDetectorTest : LintDetectorTest() {
    override fun getDetector() = UiThemeDetector()
    override fun getIssues() = listOf(UiThemeDetector.ISSUE)

    @Test fun testLauncherIdentityDoesNotExemptApplicationColorsOrHostBindings() {
        lint().files(xml("res/values/launcher_colors.xml", """
            <resources>
                <color name="rc_icon_background">#123456</color>
                <color name="rc_icon_foreground">#ffffff</color>
                <color name="rc_icon_accent">#abcdef</color>
                <color name="application_panel">#112233</color>
                <style name="AppHost"><item name="android:windowBackground">@color/rc_icon_background</item></style>
            </resources>
        """).indented(), xml("res/values/colors.xml", """
            <resources><color name="rc_icon_background">#123456</color></resources>
        """).indented()).run().expectErrorCount(3)
    }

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

    @Test fun testLocalDrawableAndLayoutAppearanceFail() {
        lint().files(xml("res/drawable/local_panel.xml", """
            <shape xmlns:android="http://schemas.android.com/apk/res/android">
                <corners android:radius="20dp" />
            </shape>
        """).indented(), xml("res/layout/local_row.xml", """
            <TextView xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="wrap_content" android:layout_height="wrap_content"
                android:paddingStart="20dp" android:contentDescription="Browser" />
        """).indented()).run().expectErrorCount(2)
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
