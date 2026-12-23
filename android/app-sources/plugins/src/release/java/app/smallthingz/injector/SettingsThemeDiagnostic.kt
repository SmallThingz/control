package app.smallthingz.injector

import android.content.Context
import android.view.View
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeThemeMode

/** Release contains no diagnostic reads, strings, callbacks or logs. */
internal object SettingsThemeDiagnostic {
    @Suppress("UNUSED_PARAMETER")
    fun beginMirror(context: Context, mode: NativeThemeMode, independent: Boolean, argument: Int): Long = 0L

    @Suppress("UNUSED_PARAMETER")
    fun endMirror(sequence: Long, context: Context, failure: RuntimeException?) = Unit

    @Suppress("UNUSED_PARAMETER")
    class Phases {
        fun markBuild(index: Int) = Unit
        fun requestRefresh() = Unit
        fun beginRefresh(): Long = 0L
        fun endRefresh(startNs: Long) = Unit
    }

    @Suppress("UNUSED_PARAMETER")
    fun observeContextsAfterResume(activity: InjectorActivity, root: View, screen: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun observeLightWindow(activity: InjectorActivity, surface: View, screen: String): AutoCloseable? = null

    @Suppress("UNUSED_PARAMETER")
    fun install(activity: PermissionsActivity, root: View, scheme: NativeColorScheme,
        buildStartNs: Long, buildEndNs: Long, phases: Phases?) = Unit
}
