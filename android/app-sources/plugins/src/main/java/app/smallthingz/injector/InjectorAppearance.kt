package app.smallthingz.injector

import android.content.Context
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.injector.InjectAppearance

internal typealias ActionButton = smallthingz.ui.injector.InjectActionButton

/** The app owns theme selection, localized copy and operation lifetime; shared UI owns rendering. */
internal class InjectorAppearance(context: Context) : InjectAppearance(context, injectorTheme(context)) {
    fun addPluginButton(onClick: () -> Unit): ActionButton = addButton("Add plugin", onClick)

    fun dialogActions(owned: MutableList<AutoCloseable>, confirmText: String,
        dismissal: InjectorPanelDismissal, confirmIcon: MaterialRoundedIcon? = null,
        confirm: () -> Unit): SettingsActionPair = confirmationActions(
        cancelText = "Cancel", confirmText = confirmText, onCancel = dismissal::cancel,
        confirmIcon = confirmIcon, destructive = confirmText in listOf("Delete", "Revoke", "Remove"),
        onConfirm = confirm,
    ).also {
        owned += it.cancelButton
        owned += it.confirmButton
    }
}
