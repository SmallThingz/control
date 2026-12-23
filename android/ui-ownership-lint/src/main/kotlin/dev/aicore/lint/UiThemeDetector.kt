package dev.aicore.lint

import com.android.resources.ResourceFolderType
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.ResourceXmlDetector
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.XmlContext
import org.w3c.dom.Attr
import org.w3c.dom.Element

class UiThemeDetector : ResourceXmlDetector() {
    override fun appliesTo(folderType: ResourceFolderType) =
        folderType in setOf(ResourceFolderType.VALUES, ResourceFolderType.LAYOUT, ResourceFolderType.DRAWABLE)

    override fun getApplicableElements() = listOf("item", "color", "dimen", "shape", "selector")
    override fun getApplicableAttributes() = layoutAttributes

    override fun visitAttribute(context: XmlContext, attribute: Attr) {
        if (context.resourceFolderType != ResourceFolderType.LAYOUT ||
            attribute.namespaceURI != "http://schemas.android.com/apk/res/android") return
        val id = occurrenceId(attribute.value)
        context.report(ISSUE, attribute, context.getLocation(attribute),
            "Move ${attribute.ownerElement.tagName} / ${attribute.name} to its library-owned layout [$id]")
    }

    override fun visitElement(context: XmlContext, element: Element) {
        if (context.resourceFolderType == ResourceFolderType.DRAWABLE &&
            element === element.ownerDocument.documentElement && element.tagName in setOf("shape", "selector")) {
            val id = occurrenceId(context.getContents()?.toString().orEmpty())
            context.report(ISSUE, element, context.getNameLocation(element),
                "Move drawable ${element.tagName} appearance to its library-owned component [$id]")
            return
        }
        if (context.resourceFolderType != ResourceFolderType.VALUES) return
        val style = element.parentNode as? Element ?: return
        val type = if (element.tagName == "item") element.getAttribute("type") else element.tagName
        if (style.tagName == "resources" && type in setOf("color", "dimen")) {
            val name = element.getAttribute("name")
            // Reviewed OS launcher identity, used only by ic_launcher/ic_rc_foreground.
            // App code, host styles and layouts using any color still pass through their
            // independent appearance checks; this is not a general resource-file exemption.
            if (type == "color" && context.file.name == "launcher_colors.xml" && name in launcherIdentityColors) return
            val id = occurrenceId(element.textContent.trim())
            context.report(ISSUE, element, context.getLocation(element),
                "Move local $type resource $name to its library-owned component [$id]")
            return
        }
        if (style.tagName != "style") return
        val name = element.getAttribute("name")
        if (name !in hostAttributes) return
        val id = occurrenceId(element.textContent.trim())
        context.report(ISSUE, element, context.getLocation(element),
            "Use the shared host theme for ${style.getAttribute("name")} / $name [$id]")
    }

    companion object {
        private val launcherIdentityColors = setOf("rc_icon_background", "rc_icon_foreground", "rc_icon_accent")
        private val layoutAttributes = listOf("background", "backgroundTint", "tint", "textColor", "textSize",
            "fontFamily", "elevation", "padding", "paddingHorizontal", "paddingVertical", "paddingStart", "paddingEnd",
            "paddingLeft", "paddingRight", "paddingTop", "paddingBottom", "layout_margin", "layout_marginStart",
            "layout_marginEnd", "layout_marginTop", "layout_marginBottom", "layout_marginLeft", "layout_marginRight")
        private val hostAttributes = setOf("android:fontFamily", "android:colorAccent", "android:windowBackground",
            "android:statusBarColor", "android:navigationBarColor", "android:windowLightStatusBar",
            "android:windowLightNavigationBar", "android:backgroundDimAmount")
        val ISSUE = Issue.create(
            id = "ControlUiTheme",
            briefDescription = "Application resources define a visual theme override",
            explanation = "Reference the shared semantic host theme to inherit its Android visual attributes.",
            category = Category.CORRECTNESS, priority = 7, severity = Severity.ERROR,
            implementation = Implementation(UiThemeDetector::class.java, Scope.RESOURCE_FILE_SCOPE),
        )
    }
}
