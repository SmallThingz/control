package dev.aicore.app.phone.browser

import android.app.assist.AssistStructure
import android.view.View
import android.view.ViewStructure
import android.view.autofill.AutofillValue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class BrowserAutofillStructureTest {
    @Test fun proxyPreservesRealPlatformFieldsAndExactRawOrigins() {
        val assist = AssistStructure()
        val node = ReflectionHelpers.callConstructor(AssistStructure.ViewNode::class.java)
        val type = Class.forName("android.app.assist.AssistStructure\$ViewNodeBuilder")
        val actual = type.getDeclaredConstructor(AssistStructure::class.java,AssistStructure.ViewNode::class.java,
            Boolean::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(assist,node,false) as ViewStructure
        val capture = BrowserAutofillOriginCapture()
        val proxy = BrowserAutofillStructure(actual,capture::record) { raw -> raw?.let(BrowserAddress::httpsOrigin) }
        val origin = "https://login.example.test:8443"
        val document = BrowserAutofillDocument(origin,17)
        proxy.setWebDomain("$origin/")
        assertEquals("login.example.test",node.webDomain)
        assertEquals("https",node.webScheme)
        assertEquals(origin,capture.verified(document,document))
        val host = View(RuntimeEnvironment.getApplication()).autofillId
        proxy.setAutofillId(host)
        proxy.setChildCount(3)
        val child=proxy.newChild(0)
        assertTrue(child is BrowserAutofillStructure)
        child.setAutofillId(host,17)
        child.setAutofillType(View.AUTOFILL_TYPE_TEXT)
        child.setAutofillValue(AutofillValue.forText("synthetic fixture"))
        assertEquals("synthetic fixture",requireNotNull(node.getChildAt(0).autofillValue).textValue.toString())
        assertEquals(host,proxy.autofillId)
        assertEquals(3,proxy.childCount)
        assertSame(actual.extras,proxy.extras)
        val fieldOrigin="app.smallthingz.control.autofill.FIELD_ORIGIN"
        child.setWebDomain("$origin/")
        assertEquals("login.example.test",node.getChildAt(0).webDomain)
        assertEquals(origin,node.getChildAt(0).extras?.getString(fieldOrigin))
        val other=proxy.newChild(1)
        other.setWebDomain("https://login.example.test:9443/")
        assertEquals("login.example.test",node.getChildAt(1).webDomain)
        assertEquals("https://login.example.test:9443",node.getChildAt(1).extras?.getString(fieldOrigin))
        other.setWebDomain("https://other.example.test:9443/")
        assertEquals("other.example.test",node.getChildAt(1).webDomain)
        assertNull(node.getChildAt(1).extras?.getString(fieldOrigin)) // Duplicate raw origin is ambiguous.
        proxy.newChild(2)
        assertNull(node.getChildAt(2).extras?.getString(fieldOrigin)) // Missing is never inferred.
        assertEquals(origin,capture.verified(document,document)) // Field authority does not mutate form authority.
        proxy.setWebDomain("https://login.example.test:9443/")
        assertNull(capture.verified(document,document))
    }
}
