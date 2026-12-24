package dev.aicore.app.phone

import android.content.Context
import android.view.View
import android.view.Gravity
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import dev.aicore.app.R
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.reverb.ReverbBrowserPanelSetting
import smallthingz.ui.reverb.ReverbBrowserPanelSettingRow

internal fun Context.settingsAction(style: PhoneStyle, label: Int, icon: Int, action: () -> Unit) =
    ReverbBrowserPanelSettingRow(this, style.reverbTheme,
        ReverbBrowserPanelSetting(getString(label), icon = getDrawable(icon), actionId = resources.getResourceEntryName(label))) {
        action()
    }

/** Inline repository fields and Git operations for the Sync page. */
internal class PersonalAppsRepositorySettings(
    private val context: Context,
    private val style: PhoneStyle,
    private val available: () -> Boolean,
    private val feedback: (Int) -> Unit,
) : AutoCloseable {
    private enum class Field { ACCOUNT, REMOTE }
    private class FocusReturn(val operation: Any, val button: View, val fallback: View?)
    private val repository = PersonalAppsRepository(context)
    private val updates = context.getSharedPreferences("apps-repository-updates", Context.MODE_PRIVATE)
    private val PersonalAppsSelection.identity get() = "$account\n$remote\n$githubCli"

    fun onResume() {
        val optedIn = updates.getString("source", null) ?: return
        val now = System.currentTimeMillis()
        if (now - updates.getLong("attempt", 0L) in 0L until 30 * 60_000L ||
            PersonalAppsGit.busy || !LocalApps.isEnabled(context) || !context.phoneActionUnlocked()) return
        val selected = runCatching { repository.read() }.getOrNull() ?: return
        if (selected.identity != optedIn || TermuxWorkspace.accessState(context) != "probe_required") return
        updates.edit().putLong("attempt", now).apply()
        PersonalAppsGit.run(context.applicationContext, selected, PersonalAppsOperation.UPDATE, sync = true) {}
    }

    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var refreshFields: (() -> Unit)? = null
    private var dispose: (() -> Unit)? = null

    fun bind() {
        if (refreshFields == null) build()
        refreshFields?.invoke()
    }

    private fun build() {
        val initial = runCatching { repository.read() }.onFailure {
            feedback(R.string.apps_repository_invalid_config)
        }.getOrNull()
        var account = initial?.account.orEmpty()
        var remote = initial?.remote.orEmpty()
        var githubCli = initial?.githubCli ?: true
        var operationOwner: Any? = null
        var focusReturn: FocusReturn? = null
        var focusObserver: ViewTreeObserver? = null
        var clearFocusReturn: () -> Unit = {}
        val focusChanged = ViewTreeObserver.OnGlobalFocusChangeListener { _, next ->
            if (focusReturn?.fallback !== next) clearFocusReturn()
        }
        val windowFocusChanged = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) clearFocusReturn()
        }
        clearFocusReturn = {
            focusReturn = null
            focusObserver?.takeIf { it.isAlive }?.apply {
                removeOnGlobalFocusChangeListener(focusChanged)
                removeOnWindowFocusChangeListener(windowFocusChanged)
            }
            focusObserver = null
        }
        fun armFocusReturn(button: View, operation: Any) {
            clearFocusReturn()
            focusReturn = FocusReturn(operation, button, view.rootView.findFocus())
            focusObserver = view.viewTreeObserver.also {
                it.addOnGlobalFocusChangeListener(focusChanged)
                it.addOnWindowFocusChangeListener(windowFocusChanged)
            }
        }
        val body = view
        var refresh: () -> Unit = {}
        val fields = CredentialFieldGroup(context, style.reverbTheme.controls,
            listOf(
                CredentialFieldSpec(Field.ACCOUNT, context.getString(R.string.apps_repository_account),
                    keyboard = CredentialKeyboard.TEXT, maxInputLength = 128),
                CredentialFieldSpec(Field.REMOTE, context.getString(R.string.apps_repository_url),
                    keyboard = CredentialKeyboard.URI, maxInputLength = 2048),
            ), actions = emptySet(), onAction = {}, onEdit = { field, value ->
                if (field == Field.ACCOUNT) account = value else remote = value
            })
        val authentication = style.toggle(context.getString(R.string.apps_repository_github_cli)) {
            githubCli = it
            refresh()
        }
        val automatic = style.toggle(context.getString(R.string.apps_repository_auto)) { enabled ->
            val current = runCatching { repository.read() }.getOrNull()
            if (available() && view.hasWindowFocus() && !PersonalAppsGit.busy && current != null) {
                updates.edit().putString("source", if (enabled) current.identity else null).remove("attempt").apply()
            }
            refresh()
        }
        body.addView(fields.view)
        body.addView(authentication)
        body.addView(automatic)
        val actions = LinearLayout(context).apply { gravity = Gravity.END }
        body.addView(actions)
        var completion: AutoCloseable? = null
        val handlers = PersonalAppsOperation.entries.associateWith { operation ->
            val action: () -> Unit = action@{
                if (!available() || !view.isShown || !view.hasWindowFocus() || PersonalAppsGit.busy) return@action
                val selection = runCatching {
                    val current = repository.read()
                    if (operation == PersonalAppsOperation.UPDATE || operation == PersonalAppsOperation.PREVIEW) {
                        requireNotNull(current)
                    } else {
                        val proposed = PersonalAppsSelection.create(account, remote, githubCli,
                            termuxHomeForUser(android.os.Process.myUid() / 100000))
                        if (current?.remote == proposed.remote && current.account == proposed.account &&
                            current.githubCli == proposed.githubCli) current else proposed
                    }
                }.getOrElse {
                    feedback(R.string.apps_repository_invalid_input)
                    return@action
                }
                completion?.close()
                operationOwner = Any()
                completion = PersonalAppsGit.run(context, selection, operation,
                    sync = operation == PersonalAppsOperation.UPDATE) { result ->
                    result.onSuccess {
                        account = it.account
                        remote = it.remote
                        githubCli = it.githubCli
                        feedback(if (operation == PersonalAppsOperation.PREVIEW || operation == PersonalAppsOperation.UPDATE)
                            R.string.apps_repository_preview_ready
                            else R.string.apps_repository_selected)
                    }.onFailure { feedback(repositoryFailureMessage(it)) }
                    refresh()
                    operationOwner = null
                }
            }
            action
        }
        val buttons = handlers.mapValues { (operation, action) ->
            val (icon, label) = when (operation) {
                PersonalAppsOperation.SELECT -> R.drawable.rc_material_check to R.string.apps_repository_select
                PersonalAppsOperation.CREATE -> R.drawable.rc_material_add to R.string.apps_repository_create
                PersonalAppsOperation.UPDATE -> R.drawable.rc_material_refresh to R.string.apps_repository_update
                PersonalAppsOperation.PREVIEW -> R.drawable.rc_material_visibility to R.string.apps_repository_preview
            }
            style.toolbarIcon(icon, context.getString(label), action).also {
                actions.addView(it, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
            }
        }
        refresh = {
            val editable = available() && !PersonalAppsGit.busy
            // Remember only keyboard focus displaced by this page's busy binding.
            val captured = buttons.values.map { it.accessibilityAction }.firstOrNull { button ->
                operationOwner != null && PersonalAppsGit.busy && view.hasWindowFocus() && button.isShown &&
                    button.isEnabled && button.isFocused && !button.isInTouchMode
            }
            fields.bind(listOf(
                CredentialFieldState(Field.ACCOUNT, account, enabled = editable),
                CredentialFieldState(Field.REMOTE, remote, enabled = editable,
                    placeholder = "https://github.com/<account>/control-scripts.git"),
            ), emptyList())
            style.bindToggle(authentication, githubCli, editable)
            val current = runCatching { repository.read() }.getOrNull()
            style.bindToggle(automatic, current != null && current.identity == updates.getString("source", null),
                editable && current != null)
            buttons.forEach { (operation, button) ->
                val enabled = when (operation) {
                    PersonalAppsOperation.CREATE -> githubCli
                    PersonalAppsOperation.SELECT -> true
                    else -> current != null
                }
                style.bindToolbarIcon(button, editable && enabled, handlers.getValue(operation))
            }
            if (captured != null) armFocusReturn(captured, checkNotNull(operationOwner))
            if (!PersonalAppsGit.busy) {
                val restore = focusReturn
                clearFocusReturn()
                if (restore != null && restore.operation === operationOwner && editable && view.isShown &&
                    view.hasWindowFocus() && view.rootView.findFocus() === restore.fallback &&
                    restore.button.isAttachedToWindow && restore.button.isShown && restore.button.isEnabled &&
                    !restore.button.isInTouchMode) restore.button.requestFocus()
            }
        }
        val observation = PersonalAppsGit.observe { refresh() }
        refreshFields = refresh
        dispose = {
            clearFocusReturn()
            operationOwner = null
            completion?.close()
            observation.close()
            fields.close()
            authentication.close()
            automatic.close()
        }
    }

    override fun close() {
        dispose?.invoke()
        dispose = null
        refreshFields = null
        view.removeAllViews()
    }
}

private fun repositoryFailureMessage(error: Throwable): Int = when ((error as? PersonalAppsFailure)?.reason) {
    "missing_git", "termux_unavailable" -> R.string.apps_repository_termux_setup
    "github_login" -> R.string.apps_repository_github_login
    "dirty_checkout" -> R.string.apps_repository_dirty
    "unpublished_commits" -> R.string.apps_repository_unpublished
    "busy" -> R.string.apps_repository_busy
    "invalid_source", "source_too_large", "source_changed" -> R.string.apps_repository_invalid_source
    "native_source_invalid" -> R.string.apps_repository_native_source_invalid
    else -> R.string.apps_repository_failed
}
