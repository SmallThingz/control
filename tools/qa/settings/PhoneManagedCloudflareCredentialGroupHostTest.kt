package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.text.method.PasswordTransformationMethod
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ScrollView
import dev.aicore.app.R
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.common.CredentialActionState
import smallthingz.ui.common.CredentialActionTarget
import smallthingz.ui.common.CredentialFieldAction
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.reverb.ReverbControlScreenSections
import smallthingz.ui.reverb.ReverbEnvironment
import smallthingz.ui.reverb.ReverbStandardIconButtonView

/** Actual managed factory/shared controls; synthetic public bind inputs and callback recorder.
 * HOST_COMPONENT only: host lifecycle supplies window focus explicitly. This is not
 * PhoneActivity focus, production action-state policy, generation, clipboard or provider proof.
 * No private product access, fake editors, alternate rendering or settings writes.
 * Source preparation only until the coordinator admits a serial compiler/runtime window.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class,
    qualifiers = "en-rUS-w380dp-h297dp-mdpi",
    instrumentedPackages = ["smallthingz.ui.animation.view"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneManagedCloudflareCredentialGroupHostTest {
    class Host : Activity() {
        override fun onCreate(state: Bundle?) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar)
            super.onCreate(state)
        }
    }

    private lateinit var controller: ActivityController<Host>
    private lateinit var activity: Host
    private lateinit var group: CredentialFieldGroup<PhoneTunnelCredentialField>
    private lateinit var details: PhoneManagedCloudflareDetails
    private var rotations = 0
    private lateinit var scroll: ScrollView
    private val values = PhoneTunnelCredentialValues()
    private val calls = mutableListOf<CredentialActionTarget<PhoneTunnelCredentialField>>()
    private val revealed = mutableSetOf<PhoneTunnelCredentialField>()
    private val stored = StoredCloudflareOAuth(
        requireNotNull(CloudflareOAuthConfig.fromFields("https://managed.example.invalid", "synthetic-owner-key-00000000000000")),
        "12345678-1234-4123-8123-123456789abc")
    private val fields = listOf(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY,
        PhoneTunnelCredentialField.CLIENT_TOKEN, PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
        PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL,
        PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID)

    private fun open(height: Int, fontScale: Float) {
        bindClass(Class.forName("dev.aicore.app.phone.PhoneSettingsConnectionSectionsKt"), "production")
        bindClass(PhoneTunnelCredentialValues::class.java, "production")
        bindClass(PhoneTunnelCredentialField::class.java, "production")
        bindClass(PhoneManagedCloudflareCredentialGroupHostTest::class.java, "fixture")
        bindClass(R::class.java, "resources")
        val shared = Path.of(required("sharedJar")).toRealPath()
        for (type in listOf(CredentialFieldGroup::class.java, ReverbStandardIconButtonView::class.java)) {
            val entry = type.name.replace('.', '/') + ".class"
            assertEquals("jar:" + shared.toUri().toURL() + "!/" + entry, type.getResource("/$entry").toString())
        }
        RuntimeEnvironment.setQualifiers("en-rUS-w380dp-h${height}dp-mdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        activity = controller.get()
        val environment = ReverbEnvironment(activity, false).forSettings()
        val theme = environment.theme
        values.restore(TunnelProvider.CLOUDFLARE,
            listOf("synthetic-connector-only", stored.config.publicOrigin, stored.config.ownerKey))
        details = PhoneManagedCloudflareDetails(activity, ReverbControlScreenSections(activity, environment),
            theme.controls, onAction = { calls += it }, onRotate = { rotations++ })
        group = details.fields
        scroll = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(theme.palette.surface)
            addView(details.view, ViewGroup.LayoutParams(-1, -2))
        }
        activity.setContentView(scroll)
        bindInputs()
        controller.windowFocusChanged(true) // Explicit component-host lifecycle, not a production focus workaround.
        settle()
        assertEquals(380, activity.resources.displayMetrics.widthPixels)
        assertEquals(height, activity.resources.displayMetrics.heightPixels)
        assertEquals(fontScale, activity.resources.configuration.fontScale, 0f)
        assertTrue(activity.hasWindowFocus())
        val rows = descendants(group.view).filterIsInstance<NativeLabeledTextField>()
        assertEquals(6, rows.size)
        assertEquals(1, rows.map { row ->
            generateSequence(row.parent) { it.parent }.filterIsInstance<NativeGroupLayout>().first()
        }.distinct().size)
    }

    @Test fun fullNamedGroupShowsAppliedClientIdAndOneRotationAction() {
        open(640, 1f)
        assertEquals(stored.fallbackClientId, field(PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID).editor.text.toString())
        assertTrue(fields.none { CredentialFieldAction.REROLL in it.actions })
        show(details.rotate)
        val node = requireNotNull(details.rotate.createAccessibilityNodeInfo())
        try {
            val label = activity.getString(R.string.rc_cloudflare_rotate_fallback_credentials)
            assertTrue(label.contentEquals(node.contentDescription ?: node.text))
            assertTrue(node.isEnabled && node.isVisibleToUser && node.isClickable)
        } finally { node.recycle() }
        capture("00-named-full")
        assertTrue(details.rotate.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        settle()
        assertEquals(1, rotations)
        assertTrue(calls.isEmpty())
    }

    @Test fun compactManagedFieldsRejectEditsAndDispatchVisibleActionsOnce() {
        open(297, 2f)
        val original = values.snapshot(TunnelProvider.CLOUDFLARE)

        for (id in fields) {
            val editor = field(id).editor
            show(editor)
            assertTrue(editor.textSize > 20f)
            assertTrue(editor.isEnabled)
            assertNull(editor.keyListener)
            assertFalse(editor.isCursorVisible)
            assertFalse(editor.isFocusable)
            assertFalse(editor.isLongClickable)
            assertFalse("Readonly field cannot acquire input focus", editor.requestFocus())
            val node = editor.createAccessibilityNodeInfo()
            try {
                assertFalse(node.isEditable)
                assertFalse(node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT))
            } finally { node.recycle() }
            val before = editor.text.toString()
            val attempt = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "manual replacement")
            }
            assertFalse(editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, attempt))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A))
            settle()
            assertEquals(before, editor.text.toString())
            assertEquals(original, values.snapshot(TunnelProvider.CLOUDFLARE))
            assertTrue(calls.isEmpty())
        }

        for (id in listOf(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY,
            PhoneTunnelCredentialField.CLIENT_TOKEN, PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR)) {
            assertTrue(field(id).editor.transformationMethod is PasswordTransformationMethod)
            val eye = action(id, CredentialFieldAction.REVEAL)
            showAction(eye)
            if (id == PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY) capture("01-owner-masked")
            invokeOnce(eye, CredentialActionTarget(id, CredentialFieldAction.REVEAL))
            // The component reports actions; its public owner must bind the new reveal state.
            revealed += id
            bindInputs()
            settle()
            assertNull(field(id).editor.transformationMethod)
            assertFalse(field(id).editor.isFocusable)
            if (id == PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY) {
                showAction(action(id, CredentialFieldAction.COPY))
                capture("02-owner-revealed")
            }
        }
        for (id in fields) invokeOnce(action(id, CredentialFieldAction.COPY),
            CredentialActionTarget(id, CredentialFieldAction.COPY))
        assertEquals(9, calls.size)
        assertEquals(original, values.snapshot(TunnelProvider.CLOUDFLARE))

        val retainedCopy = action(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, CredentialFieldAction.COPY)
        showAction(retainedCopy)
        capture("03-origin-copy")
        controller.windowFocusChanged(false)
        settle()
        assertFalse(group.view.hasWindowFocus())
        retainedCopy.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        settle()
        assertEquals("Unfocused action cannot notify the owner", 9, calls.size)
        controller.windowFocusChanged(true)
        settle()
        invokeOnce(retainedCopy, CredentialActionTarget(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, CredentialFieldAction.COPY))
        show(details.rotate)
        capture("04-group-rotation")
        group.close()
        retainedCopy.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        settle()
        assertEquals("Closed group retires its callback", 10, calls.size)
        assertEquals(View.GONE, group.view.visibility)
        assertEquals(original, values.snapshot(TunnelProvider.CLOUDFLARE))
        println("MANAGED_GROUP compact380x297 font2 readonly6 reveal3 copy7 callbacks10 focusRetirement=true closeRetirement=true")
    }

    private fun bindInputs() {
        group.bind(fields.map { id -> CredentialFieldState(id, when (id) {
            PhoneTunnelCredentialField.CLIENT_TOKEN -> maskedClientTokenText("synthetic-client-only", id in revealed)
            PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID -> values.appliedCloudflareClientId(stored).orEmpty()
            PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL -> values[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN] + "/mcp"
            else -> values[id]
        }, revealed = id in revealed) }, fields.flatMap { id ->
            id.actions.filter { kind ->
                kind != CredentialFieldAction.COPY || !id.isClientToken || id in revealed
            }.map { kind ->
                val enabled = kind != CredentialFieldAction.COPY || id.keyboard != CredentialKeyboard.PASSWORD || id in revealed
                CredentialActionState(CredentialActionTarget(id, kind), label(id, kind), enabled)
            }
        })
    }
    private fun label(id: PhoneTunnelCredentialField, action: CredentialFieldAction): String = when (action) {
        CredentialFieldAction.COPY -> activity.getString(if (id.isClientToken) R.string.rc_token_copy else R.string.rc_connection_copy)
        CredentialFieldAction.REVEAL -> when (id) {
            PhoneTunnelCredentialField.CLIENT_TOKEN -> activity.getString(if (id in revealed) R.string.rc_client_token_hide
                else R.string.rc_client_token_show)
            PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR -> activity.getString(if (id in revealed) R.string.rc_cloudflare_connector_hide
                else R.string.rc_cloudflare_connector_show)
            else -> activity.getString(if (id in revealed) R.string.rc_tunnel_hide_field else R.string.rc_tunnel_show_field,
                activity.getString(id.label))
        }
        CredentialFieldAction.REROLL -> error("Named fields have no individual rotation action")
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun field(id: PhoneTunnelCredentialField): NativeLabeledTextField =
        descendants(group.view).filterIsInstance<NativeLabeledTextField>().single { field ->
            val node = field.editor.createAccessibilityNodeInfo()
            try { node.hintText?.toString() == activity.getString(id.label) } finally { node.recycle() }
        }
    private fun action(id: PhoneTunnelCredentialField, kind: CredentialFieldAction): View {
        val trailing = field(id).trailingHost
        // Standalone shared action nodes exist only inside the visible viewport.
        // Scroll through the public View API before asking for their semantics.
        show(trailing)
        return descendants(trailing).single { view ->
            val node = view.createAccessibilityNodeInfo()
            try { view.isShown && node != null && node.contentDescription?.toString() == label(id, kind) &&
                node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            } finally { node?.recycle() }
        }
    }
    private fun show(view: View) {
        assertTrue(view.isAttachedToWindow && view.isShown)
        view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        settle()
        val visible = Rect()
        assertTrue(view.getGlobalVisibleRect(visible))
        assertEquals(view.width, visible.width())
        assertEquals(view.height, visible.height())
    }
    private fun showAction(view: View) {
        val wrapper = generateSequence(view.parent) { it.parent }.filterIsInstance<ReverbStandardIconButtonView>().first()
        show(wrapper)
        show(view)
        assertTrue(wrapper.width >= 48 && wrapper.height >= 48) // Fixture is mdpi.
        val bounds = Rect()
        val viewport = Rect()
        assertTrue(wrapper.getGlobalVisibleRect(bounds))
        assertEquals(wrapper.width, bounds.width())
        assertEquals(wrapper.height, bounds.height())
        assertTrue(scroll.getGlobalVisibleRect(viewport))
        assertTrue(viewport.contains(bounds))
        assertTrue(view.isEnabled && view.hasWindowFocus())
        val screen = IntArray(2)
        scroll.getLocationOnScreen(screen)
        val screenViewport = Rect(screen[0], screen[1], screen[0] + scroll.width, screen[1] + scroll.height)
        val node = view.createAccessibilityNodeInfo()
        try {
            assertTrue(node.isEnabled && node.isVisibleToUser)
            node.getBoundsInScreen(bounds)
            assertEquals(view.width, bounds.width())
            assertEquals(view.height, bounds.height())
            assertTrue(screenViewport.contains(bounds))
        } finally { node.recycle() }
    }
    private fun invokeOnce(view: View, expected: CredentialActionTarget<PhoneTunnelCredentialField>) {
        showAction(view)
        val before = calls.toList()
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        settle()
        assertEquals(before + expected, calls)
    }
    private fun capture(name: String) {
        val directory = Path.of(required("output")).toRealPath()
        val decor = activity.window.decorView
        assertTrue(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus())
        assertEquals(380, decor.width)
        assertEquals(activity.resources.displayMetrics.heightPixels, decor.height)
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            decor.draw(Canvas(bitmap))
            Files.newOutputStream(directory.resolve("$name.png"), StandardOpenOption.CREATE_NEW).use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
        println("MANAGED_GROUP_PNG " + directory.resolve("$name.png") + " requiresVisualInspection=true")
    }
    private fun bindClass(type: Class<*>, root: String) {
        val path = Path.of(required(root)).toRealPath().resolve(type.name.replace('.', '/') + ".class")
        val url = requireNotNull(type.getResource("/" + type.name.replace('.', '/') + ".class"))
        assertEquals(path.toUri().toURL(), url)
        url.openStream().use { assertArrayEquals(Files.readAllBytes(path), it.readBytes()) }
        println("LOADED_RESOURCE " + type.name + " " + url)
    }
    private fun required(key: String) = requireNotNull(System.getProperty("control.managedGroup.$key"))
    private fun settle() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
    @After fun close() {
        try { if (::group.isInitialized) group.close() } finally {
            if (::controller.isInitialized) controller.pause().stop().destroy()
            values.clear()
        }
    }
    companion object {
        @JvmStatic fun main(args: Array<String>) {
            require(args.isEmpty())
            val result = org.junit.runner.JUnitCore().run(PhoneManagedCloudflareCredentialGroupHostTest::class.java)
            result.failures.forEach { System.err.println(it.trace) }
            println("MANAGED_GROUP_HOST run=${result.runCount} failures=${result.failureCount}" +
                " ignored=${result.ignoreCount} assumptions=${result.assumptionFailureCount}")
            kotlin.system.exitProcess(if (result.wasSuccessful() && result.runCount == 2 &&
                result.ignoreCount == 0 && result.assumptionFailureCount == 0) 0 else 1)
        }
    }
}
