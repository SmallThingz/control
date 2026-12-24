package dev.aicore.app.phone

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import dev.aicore.app.R
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldSpec
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.CredentialKeyboard
import smallthingz.ui.components.NativeActionSheet

import smallthingz.ui.reverb.ReverbBrowserPanelSetting
import smallthingz.ui.reverb.ReverbBrowserPanelSettingRow

internal fun Context.settingsAction(style: PhoneStyle, label: Int, icon: Int, action: () -> Unit) =
    ReverbBrowserPanelSettingRow(this, style.reverbTheme,
        ReverbBrowserPanelSetting(getString(label), icon = getDrawable(icon), actionId = resources.getResourceEntryName(label))) {
        action()
    }

/** A small settings sheet around the user's existing Git installation and account. */
internal class PersonalAppsRepositorySettings(
    private val context: Context,
    private val style: PhoneStyle,
    private val available: () -> Boolean,
    private val feedback: (Int) -> Unit,
) : AutoCloseable {
    private enum class Field { ACCOUNT, REMOTE }
    private class FocusReturn(val operation: Any, val button: View, val fallback: View?)
    private var sheet: NativeActionSheet? = null
    private var refreshSheet: (() -> Unit)? = null
    private val repository = PersonalAppsRepository(context)
    private val row = context.settingsAction(style, R.string.apps_repository_title, R.drawable.rc_material_language) { show() }

    val view get() = row.view

    fun bind() {
        view.isEnabled = available()
        refreshSheet?.invoke()
    }

    private fun show() {
        if (!available() || !view.hasWindowFocus() || sheet != null) return
        val initial = runCatching { repository.read() }.getOrElse {
            feedback(R.string.apps_repository_invalid_config)
            return
        }
        var account = initial?.account.orEmpty()
        var remote = initial?.remote.orEmpty()
        var githubCli = initial?.githubCli ?: true
        lateinit var dialog: NativeActionSheet
        dialog = style.informationalSheet(view, context.getString(R.string.apps_repository_title)) { dialog.dismiss() }
        sheet = dialog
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
            dialog.setOnKeyListener(null)
        }
        fun armFocusReturn(button: View, operation: Any) {
            clearFocusReturn()
            focusReturn = FocusReturn(operation, button, dialog.contentView.rootView.findFocus())
            focusObserver = dialog.contentView.viewTreeObserver.also {
                it.addOnGlobalFocusChangeListener(focusChanged)
                it.addOnWindowFocusChangeListener(windowFocusChanged)
            }
            dialog.setOnKeyListener { _, _, event ->
                // The activation's trailing UP is not subsequent keyboard navigation.
                if (event.action == KeyEvent.ACTION_DOWN) clearFocusReturn()
                false
            }
        }
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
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
        val location = style.text(secondary = true)
        body.addView(fields.view)
        body.addView(authentication)
        body.addView(style.text(context.getString(R.string.apps_repository_help), secondary = true))
        body.addView(location)
        var completion: AutoCloseable? = null
        val buttons = PersonalAppsOperation.entries.associateWith { operation ->
            style.button(context.getString(when (operation) {
                PersonalAppsOperation.SELECT -> R.string.apps_repository_select
                PersonalAppsOperation.CREATE -> R.string.apps_repository_create
                PersonalAppsOperation.UPDATE -> R.string.apps_repository_update
                PersonalAppsOperation.PREVIEW -> R.string.apps_repository_preview
            })) action@{
                if (!available() || !dialog.contentView.hasWindowFocus() || PersonalAppsGit.busy) return@action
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
                completion = PersonalAppsGit.run(context, selection, operation) { result ->
                    result.onSuccess {
                        account = it.account
                        remote = it.remote
                        githubCli = it.githubCli
                        feedback(if (operation == PersonalAppsOperation.PREVIEW) R.string.apps_repository_preview_ready
                            else R.string.apps_repository_selected)
                    }.onFailure { feedback(repositoryFailureMessage(it)) }
                    refresh()
                    operationOwner = null
                }
            }.also(body::addView)
        }
        refresh = {
            val editable = available() && !PersonalAppsGit.busy
            // Remember only keyboard focus displaced by this sheet's busy binding.
            val captured = buttons.values.firstOrNull { button ->
                operationOwner != null && PersonalAppsGit.busy && dialog.contentView.hasWindowFocus() && button.isShown &&
                    button.isEnabled && button.isFocused && !button.isInTouchMode
            }
            fields.bind(listOf(
                CredentialFieldState(Field.ACCOUNT, account, enabled = editable),
                CredentialFieldState(Field.REMOTE, remote, enabled = editable,
                    placeholder = "https://github.com/<account>/control-scripts.git"),
            ), emptyList())
            style.bindToggle(authentication, githubCli, editable)
            val current = runCatching { repository.read() }.getOrNull()
            location.text = current?.checkout.orEmpty()
            location.visibility = if (current == null) View.GONE else View.VISIBLE
            buttons.forEach { (operation, button) ->
                val enabled = when (operation) {
                    PersonalAppsOperation.CREATE -> githubCli
                    PersonalAppsOperation.SELECT -> true
                    else -> current != null
                }
                style.bindButton(button, editable && enabled)
            }
            if (captured != null) armFocusReturn(captured, checkNotNull(operationOwner))
            if (!PersonalAppsGit.busy) {
                val restore = focusReturn
                clearFocusReturn()
                if (restore != null && restore.operation === operationOwner && editable && sheet === dialog && dialog.isShowing &&
                    dialog.contentView.hasWindowFocus() && dialog.contentView.rootView.findFocus() === restore.fallback &&
                    restore.button.isAttachedToWindow && restore.button.isShown && restore.button.isEnabled &&
                    !restore.button.isInTouchMode) restore.button.requestFocus()
            }
        }
        val observation = PersonalAppsGit.observe { refresh() }
        refreshSheet = refresh
        dialog.setContent(body, View(context), emptyList(), scrollable = true)
        dialog.setTitle(context.getString(R.string.apps_repository_title))
        dialog.setOnDismissListener {
            clearFocusReturn()
            operationOwner = null
            completion?.close()
            observation.close()
            fields.close()
            if (sheet === dialog) {
                sheet = null
                refreshSheet = null
            }
        }
        refresh()
        try { dialog.show() } catch (_: android.view.WindowManager.BadTokenException) { dialog.dismiss() }
    }

    override fun close() { sheet?.dismiss(); sheet = null; row.close() }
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
