package dev.aicore.lint

import com.android.resources.ResourceFolderType
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.ResourceXmlDetector
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.XmlContext
import org.w3c.dom.Element

class UiThemeDetector : ResourceXmlDetector() {
    override fun appliesTo(folderType: ResourceFolderType) = folderType == ResourceFolderType.VALUES
    override fun getApplicableElements() = listOf("item")

    override fun visitElement(context: XmlContext, element: Element) {
        val style = element.parentNode as? Element ?: return
        if (style.tagName != "style") return
        val name = element.getAttribute("name")
        if (name !in hostAttributes) return
        val id = occurrenceId(element.textContent.trim())
        context.report(ISSUE, element, context.getLocation(element),
            "Use the shared host theme for ${style.getAttribute("name")} / $name [$id]")
    }

    companion object {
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
