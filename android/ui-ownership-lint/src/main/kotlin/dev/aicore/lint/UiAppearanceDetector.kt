package dev.aicore.lint

import com.android.tools.lint.client.api.UElementHandler
import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Location
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import com.intellij.psi.PsiVariable
import com.android.tools.lint.detector.api.ConstantEvaluator
import org.jetbrains.uast.UVariable
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.toUElementOfType
import org.jetbrains.uast.visitor.AbstractUastVisitor
import java.security.MessageDigest
import org.jetbrains.uast.UBinaryExpression
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UPrefixExpression
import org.jetbrains.uast.UPostfixExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.getParentOfType

/** Include the actual policy arguments in the baseline identity, including constants and lambdas. */
internal fun occurrenceId(source: String): String =
    MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        .take(12).joinToString("") { "%02x".format(it) }

class UiAppearanceDetector : Detector(), SourceCodeScanner {
    override fun getApplicableUastTypes() = listOf<Class<out UElement>>(UCallExpression::class.java, UMethod::class.java,
        UBinaryExpression::class.java, UPrefixExpression::class.java, UPostfixExpression::class.java)

    private data class Occurrence(val start: Int, val end: Int, val message: String)

    override fun createUastHandler(context: JavaContext) = object : UElementHandler() {
        // Each handler visits one source file; the detector has one issue ID.
        private val reported = mutableSetOf<Occurrence>()

        private fun reportOnce(node: UElement, location: Location, message: String) {
            val range = node.sourcePsi?.textRange
            if (range == null || reported.add(Occurrence(range.startOffset, range.endOffset, message))) {
                context.report(ISSUE, node, location, message)
            }
        }

        override fun visitBinaryExpression(node: UBinaryExpression) {
            if (node.operator.text in assignmentOperators) reportLayoutWrite(node, node.leftOperand)
        }

        override fun visitPrefixExpression(node: UPrefixExpression) {
            if (node.operator.text in incrementOperators) reportLayoutWrite(node, node.operand)
        }

        override fun visitPostfixExpression(node: UPostfixExpression) {
            if (node.operator.text in incrementOperators) reportLayoutWrite(node, node.operand)
        }

        private fun reportLayoutWrite(node: UExpression, receiver: UExpression) {
            val reference = (receiver as? UQualifiedReferenceExpression)?.selector ?: receiver
            val field = (reference as? UReferenceExpression)?.resolve() as? PsiField ?: return
            if (field.name !in layoutFields ||
                field.containingClass?.isType(context, "android.view.ViewGroup.LayoutParams") != true) return
            val source = (node.sourcePsi?.text ?: node.asSourceString()) + constants(context, node)
            reportOnce(node, context.getLocation(node),
                "Move layout parameter ${field.name} to its library-owned component [${occurrenceId(source)}]")
        }

        override fun visitMethod(node: UMethod) {
            val method = node.javaPsi
            val base = when (method.name) {
                in layoutMethods -> "android.view.View"
                "draw" -> "android.graphics.drawable.Drawable"
                else -> return
            }
            if (method.findSuperMethods().none { it.containingClass?.isType(context, base) == true }) return
            val source = node.sourcePsi?.text ?: node.asSourceString()
            reportOnce(node, context.getNameLocation(node),
                "Move custom $base.${method.name} geometry or painting to the shared library [${occurrenceId(source + constants(context, node))}]")
        }

        override fun visitCallExpression(node: UCallExpression) {
            val method = node.resolve() ?: return
            val owner = method.containingClass ?: return
            val name = owner.qualifiedName ?: return
            val member = if (method.isConstructor) "<init>" else method.name
            val rule = when {
                method.isConstructor && owner.isType(context, "android.widget.PopupWindow") -> "anchored popup"
                name.startsWith("smallthingz.ui.components.") && isAppearanceType(owner.name.orEmpty()) &&
                    (method.isConstructor || member == "copy") -> "shared appearance configuration"
                member in viewMethods && owner.isType(context, "android.view.View") -> "view appearance"
                method.isConstructor && owner.isType(context, "android.view.ViewGroup.LayoutParams") &&
                    node.valueArgumentCount >= 2 -> "layout geometry"
                member in imageMethods && owner.isType(context, "android.widget.ImageView") -> "image appearance"
                member in textMethods && owner.isType(context, "android.widget.TextView") -> "text appearance"
                member in drawableMethods && owner.isType(context, "android.graphics.drawable.Drawable") -> "drawable appearance"
                member == "setMargins" && owner.isType(context, "android.view.ViewGroup.MarginLayoutParams") -> "view margins"
                else -> return
            }
            if (member == "setPadding" && forwardsPhysicalInsets(node)) return
            val enclosing = node.getParentOfType<UMethod>()?.javaPsi
            val place = listOfNotNull(enclosing?.containingClass?.qualifiedName, enclosing?.name).joinToString(".")
            val source = (node.sourcePsi?.text ?: node.asSourceString()) + constants(context, node)
            val location = context.getNameLocation(node)
            reportOnce(node, location,
                "Use a library-owned $rule component for $name.$member in $place [${occurrenceId(source)}]")
        }
    }

    private fun PsiClass.isType(context: JavaContext, expected: String) =
        qualifiedName == expected || context.evaluator.extendsClass(this, expected, false)

    private fun isAppearanceType(name: String) =
        name.endsWith("Recipe") || name.endsWith("Style") || name.endsWith("Palette")

    // Fold resolved constant references too: changing a const val must change a baseline entry.
    private fun constants(context: JavaContext, node: UElement): String = buildString {
        node.accept(object : AbstractUastVisitor() {
            override fun visitSimpleNameReferenceExpression(node: USimpleNameReferenceExpression): Boolean {
                if (node.resolve() is PsiVariable) {
                    val value = ConstantEvaluator.evaluate(context, node)
                    if (value is Number || value is Boolean || value is String || value is Char)
                        append("|").append(node.identifier).append("=").append(value)
                }
                return super.visitSimpleNameReferenceExpression(node)
            }
        })
    }

    /** Only setPadding(sameInsets.left, sameInsets.top, sameInsets.right, sameInsets.bottom). */
    private fun forwardsPhysicalInsets(call: UCallExpression): Boolean {
        if (call.valueArgumentCount != 4) return false
        var source: PsiVariable? = null
        for ((argument, edge) in call.valueArguments.zip(listOf("left", "top", "right", "bottom"))) {
            val reference = argument as? UQualifiedReferenceExpression ?: return false
            val field = (reference.selector as? UReferenceExpression)?.resolve() as? PsiField ?: return false
            if (field.name != edge || field.containingClass?.qualifiedName !in insetTypes) return false
            val receiver = (reference.receiver as? UReferenceExpression)?.resolve() as? PsiVariable ?: return false
            if (source != null && !receiver.manager.areElementsEquivalent(source, receiver)) return false
            source = receiver
        }
        val initializer = source?.toUElementOfType<UVariable>()?.uastInitializer ?: return false
        val read = (initializer as? UQualifiedReferenceExpression)?.selector ?: initializer
        val method = (read as? UCallExpression)?.resolve() ?: return false
        return method.name in insetReaders && method.containingClass?.qualifiedName in windowInsetTypes
    }

    companion object {
        private val assignmentOperators = setOf("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", ">>>=")
        private val incrementOperators = setOf("++", "--")
        private val layoutFields = setOf("width", "height", "leftMargin", "topMargin", "rightMargin", "bottomMargin",
            "gravity", "weight", "x", "y")
        private val layoutMethods = setOf("onDraw", "onMeasure", "onLayout")
        private val imageMethods = setOf("setColorFilter", "setImageTintList", "setScaleType")
        private val insetReaders = setOf("getInsets", "getInsetsIgnoringVisibility")
        private val windowInsetTypes = setOf("android.view.WindowInsets", "androidx.core.view.WindowInsetsCompat")
        private val viewMethods = setOf("setPadding", "setPaddingRelative", "setBackgroundColor",
            "setBackgroundTintList", "setBackgroundResource", "setBackground", "setBackgroundDrawable",
            "setAlpha", "setElevation", "setTranslationX", "setTranslationY", "setScaleX", "setScaleY", "setRotation")
        private val textMethods = setOf("setTextColor", "setTextSize", "setTypeface", "setLetterSpacing", "setGravity", "setMaxLines", "setEllipsize")
        private val drawableMethods = setOf("setTint", "setTintList", "setColorFilter")
        private val insetTypes = setOf("android.graphics.Insets", "androidx.core.graphics.Insets")

        val ISSUE = Issue.create(
            id = "ControlUiAppearance",
            briefDescription = "Application code sets component appearance",
            explanation = "Control supplies content and callbacks. Use the shared UI library to own the appearance and placement of application components.",
            category = Category.CORRECTNESS, priority = 7, severity = Severity.ERROR,
            implementation = Implementation(UiAppearanceDetector::class.java, Scope.JAVA_FILE_SCOPE),
        )
    }
}
