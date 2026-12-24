package app.smallthingz.injector

import android.content.Context
import android.view.View
import android.widget.ScrollView
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.injector.InjectAppearance

internal typealias ActionButton = smallthingz.ui.injector.InjectActionButton

/** The app owns theme selection, localized copy and operation lifetime; shared UI owns rendering. */
internal class InjectorAppearance(context: Context) : InjectAppearance(context, injectorTheme(context)) {
    /** Keep the shared palette's edge treatment without platform scrollbar overlays. */
    fun scrollViewport(content: View, fill: Boolean = false) = ScrollView(content.context).apply {
        bindScrollAppearance(this)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        isFillViewport = fill
        addView(content)
    }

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
