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
    @Test fun rootProxyDelegatesRealPlatformStructureAndCapturesRawDomainOnly() {
        val assist = AssistStructure()
        val node = ReflectionHelpers.callConstructor(AssistStructure.ViewNode::class.java)
        val type = Class.forName("android.app.assist.AssistStructure\$ViewNodeBuilder")
        val actual = type.getDeclaredConstructor(AssistStructure::class.java,AssistStructure.ViewNode::class.java,
            Boolean::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(assist,node,false) as ViewStructure
        val capture = BrowserAutofillOriginCapture()
        val proxy = BrowserAutofillStructure(actual,capture::record)
        val origin = "https://login.example.test:8443"
        val document = BrowserAutofillDocument(origin,17)
        proxy.setWebDomain("$origin/")
        assertEquals("login.example.test",node.webDomain)
        assertEquals("https",node.webScheme)
        assertEquals(origin,capture.verified(document,document))
        val host = View(RuntimeEnvironment.getApplication()).autofillId
        proxy.setAutofillId(host)
        proxy.setChildCount(1)
        val child = proxy.newChild(0)
        assertFalse(child is BrowserAutofillStructure)
        child.setAutofillId(host,17)
        child.setAutofillType(View.AUTOFILL_TYPE_TEXT)
        child.setAutofillValue(AutofillValue.forText("synthetic fixture"))
        assertEquals("synthetic fixture",requireNotNull(node.getChildAt(0).autofillValue).textValue.toString())
        assertEquals(host,proxy.autofillId)
        assertEquals(1,proxy.childCount)
        assertSame(actual.extras,proxy.extras)
        child.setWebDomain("https://other.example.test:9443/")
        assertEquals("other.example.test",node.getChildAt(0).webDomain)
        assertEquals(origin,capture.verified(document,document)) // Child remains platform-owned, not root authority.
        proxy.setWebDomain("https://login.example.test:9443/")
        assertNull(capture.verified(document,document))
    }
}
