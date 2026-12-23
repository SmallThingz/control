package dev.aicore.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestMode
import org.junit.Test

class UiAppearanceDetectorTest : LintDetectorTest() {
    override fun getDetector() = UiAppearanceDetector()
    override fun getIssues() = listOf(UiAppearanceDetector.ISSUE)

    @Test fun testInheritedAndAliasedAppearanceCallsFail() {
        lint().files(kotlin("""
            package example
            import android.content.Context
            import android.widget.PopupWindow as LocalPopup
            import android.widget.TextView

            class Heading(context: Context) : TextView(context) {
                fun render() {
                    setTextColor(42)
                    setPadding(1, 2, 3, 4)
                    LocalPopup(this)
                }
            }
        """).indented()).testModes(TestMode.DEFAULT).run().expectErrorCount(3)
    }

    @Test fun testSharedRecipeMutationFailsAndSemanticConsumersPass() {
        val library = kotlin("""
            package smallthingz.ui.components
            data class NativeActionSheetStyle(val spacing: Int)
            class SemanticRow { fun bind(title: String, onClick: () -> Unit) {} }
        """).indented()
        val consumer = kotlin("""
            package example
            import smallthingz.ui.components.*
            fun show(base: NativeActionSheetStyle, row: SemanticRow, click: () -> Unit) {
                row.bind("Browser", click)
                base.copy(spacing = 24)
            }
        """).indented()
        lint().files(library, consumer).testModes(TestMode.DEFAULT).run().expectErrorCount(1)
    }

    @Test fun testPlatformFlowAndUnrelatedSameNamedMethodsPass() {
        lint().files(java("""
            package example;
            import android.graphics.Insets;
            import android.view.View;
            import android.view.Window;
            import android.view.WindowManager;
            import android.webkit.WebView;

            class Integration {
                void setPadding(int a, int b, int c, int d) {}
                void bind(View host, android.view.WindowInsets delivered, Window window, WebView web) {
                    final Insets bars = delivered.getInsets(android.view.WindowInsets.Type.systemBars());
                    host.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    host.setFilterTouchesWhenObscured(true);
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    web.loadData("article", "text/plain", "UTF-8");
                    setPadding(1, 2, 3, 4);
                }
            }
        """).indented()).testModes(TestMode.DEFAULT).run().expectClean()
    }

    @Test fun testBaselineOnlyAcceptsTheExistingCall() {
        val original = "setPadding(1, 2, 3, 4)"
        val changed = "setPadding(1, 2, 3, 9)"
        val message = "Use a library-owned view appearance component for android.view.View.setPadding " +
            "in example.Heading.bind [${occurrenceId(original)}]"
        val baseline = xml("lint-baseline.xml", """
            <issues format="6" by="lint">
                <issue id="ControlUiAppearance" message="$message">
                    <location file="src/example/Heading.java" />
                </issue>
            </issues>
        """.trimIndent())
        fun verify(statements: String, errors: Int) {
            val source = java("src/example/Heading.java", """
                package example;
                import android.content.Context;
                import android.view.View;
                class Heading extends View {
                    Heading(Context context) { super(context); }
                    void bind() { $statements }
                }
            """.trimIndent())
            lint().files(source).baseline(baseline).testModes(TestMode.DEFAULT)
                .run().expectErrorCount(errors)
        }
        verify("$original;", 0)
        verify("$changed;", 1)
        verify("$original; $changed;", 1)
    }

    @Test fun testExistingConstantBasedPaddingCannotDriftThroughBaseline() {
        val call = "setPadding(GAP, 0, 0, 0)"
        val id = occurrenceId("$call|GAP=8")
        val baseline = xml("lint-baseline.xml", """
            <issues format="6" by="lint">
                <issue id="ControlUiAppearance" message="Use a library-owned view appearance component for android.view.View.setPadding in example.Heading.bind [$id]">
                    <location file="src/example/Heading.java" />
                </issue>
            </issues>
        """.trimIndent())
        for ((gap, errors) in listOf(8 to 0, 24 to 1)) {
            val source = java("src/example/Heading.java", """
                package example;
                import android.content.Context;
                import android.view.View;
                class Heading extends View {
                    static final int GAP = $gap;
                    Heading(Context context) { super(context); }
                    void bind() { $call; }
                }
            """.trimIndent())
            lint().files(source).baseline(baseline).testModes(TestMode.DEFAULT).run().expectErrorCount(errors)
        }
    }

    @Test fun testNewViewGeometryAndPaintingOverridesFail() {
        lint().files(java("""
            package example;
            import android.content.Context;
            import android.graphics.Canvas;
            import android.view.View;
            class LocalView extends View {
                LocalView(Context context) { super(context); }
                @Override protected void onMeasure(int width, int height) { setMeasuredDimension(24, 24); }
                @Override protected void onDraw(Canvas canvas) { canvas.drawColor(42); }
            }
        """).indented()).testModes(TestMode.DEFAULT).run().expectErrorCount(2)
    }

    @Test fun testKotlinLayoutParamsSetterReportsEachPhysicalOccurrenceOnce() {
        lint().files(kotlin("""
            package example
            import android.view.View
            import android.widget.FrameLayout
            import android.widget.LinearLayout

            fun bind(view: View, select: Boolean) {
                if (select) {
                    view.layoutParams = FrameLayout.LayoutParams(-1, -2)
                } else {
                    view.layoutParams = FrameLayout.LayoutParams(-1, -2)
                }
                view.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 }
            }
        """).indented()).testModes(TestMode.DEFAULT).run().expectErrorCount(4)
    }

    @Test fun testResolvedLayoutFieldChangesFailAndBusinessFieldsPass() {
        lint().files(java("""
            package example;
            import android.view.View;
            import android.view.ViewGroup;
            class Data { int width; }
            class Integration {
                void bind(View host, ViewGroup.LayoutParams existing, Data content) {
                    existing.width = 200;
                    existing.height += 4;
                    ++existing.width;
                    existing.height--;
                    content.width = 200;
                    content.width++;
                    host.setVisibility(View.GONE);
                }
            }
        """).indented()).testModes(TestMode.DEFAULT).run().expectErrorCount(4)
    }

    @Test fun testAppDrawnDrawableFailsAndNonDrawableDrawingModelPasses() {
        lint().files(java("""
            package example;
            import android.graphics.Canvas;
            import android.graphics.ColorFilter;
            import android.graphics.drawable.Drawable;
            class LocalIcon extends Drawable {
                @Override public void draw(Canvas canvas) { canvas.drawColor(42); }
                @Override public void setAlpha(int alpha) {}
                @Override public void setColorFilter(ColorFilter filter) {}
                @Override public int getOpacity() { return 0; }
            }
            class GameModel { void draw(Canvas canvas) {} }
        """).indented()).testModes(TestMode.DEFAULT).run().expectErrorCount(1)
    }

    @Test fun testModifiedAndMixedInsetsFail() {
        lint().files(java("""
            package example;
            import android.graphics.Insets;
            import android.view.View;
            class Integration {
                void bind(View host, Insets bars, Insets other) {
                    Insets authored = Insets.of(24, 24, 24, 24);
                    host.setPadding(authored.left, authored.top, authored.right, authored.bottom);
                    host.setPadding(bars.left + 4, bars.top, bars.right, bars.bottom);
                    host.setPadding(bars.left, other.top, bars.right, bars.bottom);
                }
            }
        """).indented()).testModes(TestMode.DEFAULT).run().expectErrorCount(3)
    }
}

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
