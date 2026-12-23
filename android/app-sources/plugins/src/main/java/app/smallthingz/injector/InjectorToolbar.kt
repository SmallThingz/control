package app.smallthingz.injector

import android.content.Context
import android.graphics.Matrix
import androidx.core.graphics.PathParser
import smallthingz.ui.components.NativeLayeredMarkArt
import smallthingz.ui.components.NativeLayeredMarkPalette
import smallthingz.ui.components.NativeLayeredMarkStroke
import smallthingz.ui.components.NativeLayeredMarkView
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.icons.MaterialRoundedIconDrawable

// Launcher foreground geometry from drawable/ic_injector, in its original 108-unit viewport.
private val injectorArt by lazy {
    val path = requireNotNull(PathParser.createPathFromPathData(
        "M23,54H36 M41,47L36,50V58L41,61 M41,46H64Q66,46 66,48V60Q66,62 64,62H41Z " +
            "M49,46V51 M57,46V51 M66,42V66 M66,54H79 M79,47V61"
    ))
    path.transform(Matrix().apply { setRotate(-45f, 54f, 54f) })
    NativeLayeredMarkArt(sizeDp = 108f, viewport = 108f, strokeWidth = 3.5f, originX = 0f,
        paths = listOf(path), layers = listOf(NativeLayeredMarkStroke(0f, 1f, accent = true)))
}

internal fun injectorToolbarMark(context: Context) = NativeLayeredMarkView(context, null, injectorArt) { owner ->
    val scheme = injectorColorScheme(owner)
    NativeLayeredMarkPalette(scheme.field, scheme.primary, scheme.primary)
}

internal fun settingsToolbarGlyph(density: Float, tint: Int) =
    MaterialRoundedIconDrawable(MaterialRoundedIcon.Settings, density, tint)
