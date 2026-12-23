package app.smallthingz.injector

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

class IntegrationsActivity : InjectorActivity() {
    private var contentCreated = false
    private val ui by lazy { InjectorAppearance(this) }
    private lateinit var panels: InjectorPanels
    private lateinit var rows: LinearLayout
    private val presentationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var clientChangesJob: Job? = null
    private var writeFailure: String? = null
    private var readFailure: String? = null
    private var clients: List<ControlAccess.Client>? = null
    private var loadJob: Job? = null
    private var loading = false
    private var saving = false
    private var active = false
    private var visit = 0L
    private var loadRevision = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        contentCreated = true
        title = "Integrations"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
        }
        setContentView(root)
        bindIntegrationsWindow(root)
        panels = InjectorPanels(root, ui)
        addIntegrationsToolbar(root, ui) { finish() }
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.SECTION_VERTICAL_DP), dp(ui.spacing.HORIZONTAL_DP), dp(ui.spacing.BOTTOM_DP))
        }
        root.addView(ScrollView(this).apply { ui.bindScrollAppearance(this); addView(rows) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    override fun onStart() {
        super.onStart()
        if (!contentCreated || !entryAdmitted) return
        active = true
        // StateFlow's initial value also reconciles changes made while this Activity was stopped.
        clientChangesJob = presentationScope.launch {
            ControlAccess.clientChangesRevision.collect { refresh() }
        }
    }

    override fun onStop() {
        if (!contentCreated) { super.onStop(); return }
        active = false
        visit++
        loadRevision++
        clientChangesJob?.cancel()
        clientChangesJob = null
        loadJob?.cancel()
        loadJob = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!contentCreated || !entryAdmitted) return
        refresh()
    }

    private fun refresh() {
        if (!entryAdmitted || !active) return
        val revision = ++loadRevision
        loadJob?.cancel()
        loading = true
        render()
        loadJob = presentationScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { ControlAccess.approvedClients(applicationContext) }
                if (active && revision == loadRevision) {
                    clients = loaded
                    readFailure = null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (active && revision == loadRevision) readFailure = "Approved apps could not be loaded."
            } finally {
                if (active && revision == loadRevision) {
                    loading = false
                    render()
                }
            }
        }
    }

    private fun revoke(client: ControlAccess.Client) {
        if (!entryAdmitted || !active || saving) return
        val owner = visit
        saving = true
        writeFailure = null
        render()
        presentationScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { ControlAccess.revoke(applicationContext, client.caller) }
                if (active && owner == visit) {
                    if (saved) refresh() else writeFailure = "Access change could not be saved."
                }
            } finally {
                saving = false
                if (active && owner == visit) render()
            }
        }
    }

    private fun render() {
        if (!entryAdmitted || !active) return
        rows.removeAllViews()
        writeFailure?.let { message ->
            rows.addView(ui.paragraph(message, NativeTypographyRole.BODY_MEDIUM), item(12))
        }
        readFailure?.let { message ->
            rows.addView(NativeSettingsRow(this, ui.scheme.settingsControls).apply {
                bind(message, value = "Retry", onClick = { if (!saving) refresh() })
            }, item(12))
        }
        if (saving || loading && clients == null) {
            rows.addView(ui.paragraph(if (saving) "Saving access change…" else "Loading approved apps…",
                NativeTypographyRole.BODY_MEDIUM), item())
        }
        val snapshot = clients ?: return
        if (snapshot.isEmpty()) {
            if (!loading && readFailure == null) rows.addView(ui.paragraph("No approved apps.",
                NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted), item())
            return
        }
        rows.addView(ui.group {
            snapshot.forEachIndexed { index, client ->
                val row = integrationRow(this@IntegrationsActivity, ui, client) {
                    if (!saving) panels.confirmIntegrationRevoke(ui, client) { revoke(client) }
                }
                row.isEnabled = !saving
                addRow(row, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = index > 0 })
            }
        }, item())
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = dp(bottom)
    }

    override fun onDestroy() {
        presentationScope.cancel()
        if (contentCreated) panels.close()
        super.onDestroy()
    }
}

internal val ControlAccess.Scope.accessSummary: String
    get() = when (this) {
        ControlAccess.Scope.MANAGE -> "Full access"
    }

private fun integrationIdentityRow(context: Context, ui: InjectorAppearance, client: ControlAccess.Client): NativeSettingsRow {
    val icon = try {
        context.packageManager.getApplicationIcon(client.caller.packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        ui.icon(MaterialRoundedIcon.Info)
    }
    // The shared row tints glyphs. Keep the application artwork in its original colors.
    val appIcon = object : LayerDrawable(arrayOf(icon)) {
        override fun setTintList(tint: ColorStateList?) = Unit
    }
    return NativeSettingsRow(context, ui.scheme.settingsControls).apply {
        bind(client.label, detail = if (client.scopeNames.toSet() == PluginTool.entries.map { it.wireName }.toSet())
            client.scope.accessSummary else "Approved tools: ${client.scopeNames.joinToString(", ")}", icon = appIcon)
    }
}

internal fun integrationRow(context: Context, ui: InjectorAppearance, client: ControlAccess.Client,
    revoke: () -> Unit): View = integrationIdentityRow(context, ui, client).apply {
    val style = ControlStyle(context, ui.scheme.pageControls)
    setAccessory(ui.semanticIconAction("Revoke access for ${client.label}",
        MaterialRoundedIcon.Delete, revoke),
        FrameLayout.LayoutParams(style.dp(48), style.dp(48)))
}

internal fun InjectorPanels.confirmIntegrationRevoke(ui: InjectorAppearance, client: ControlAccess.Client,
    revoke: () -> Unit) = show("Revoke access?", showClose = false) { column, close, owned ->
    val identity = integrationIdentityRow(column.context, ui, client)
    column.addView(identity, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = (16 * column.resources.displayMetrics.density).roundToInt()
    })
    var confirmed = false
    val actions = ui.dialogActions(owned, "Revoke", close, MaterialRoundedIcon.Delete) {
        if (!confirmed) {
            confirmed = true
            close()
            revoke()
        }
    }
    column.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
}

internal fun ComponentActivity.bindIntegrationsWindow(root: View) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
    ViewCompat.requestApplyInsets(root)
}

internal fun addIntegrationsToolbar(root: LinearLayout, ui: InjectorAppearance, onBack: () -> Unit) {
    val back = ui.semanticIconAction({ root }, "Back", MaterialRoundedIcon.ArrowBack, onBack)
    root.addView(ui.centeredToolbar(back, "Integrations"), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
}

internal fun ControlAccess.Caller.reviewIdentity(includePackage: Boolean = true): String {
    val certificates = signer.split(':').joinToString("\n") { hash -> hash.chunked(8).joinToString(" ") }
    return (if (includePackage) "$packageName\n" else "") + "Android UID $uid\nSigning certificate SHA-256\n$certificates"
}
