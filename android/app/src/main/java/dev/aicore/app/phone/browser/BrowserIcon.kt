package dev.aicore.app.phone.browser

import androidx.annotation.DrawableRes
import dev.aicore.app.R

internal enum class BrowserSymbol(@DrawableRes val drawable: Int) {
    BACK(R.drawable.rc_material_arrow_back),
    FORWARD(R.drawable.rc_material_arrow_forward),
    REFRESH(R.drawable.rc_material_refresh),
    TABS(R.drawable.rc_material_filter_none),
    UNDO(R.drawable.rc_material_undo),
    MENU(R.drawable.rc_material_more_vert),
    CLOSE(R.drawable.rc_material_close),
    INSTALL(R.drawable.rc_material_file_download),
    ADD(R.drawable.rc_material_add),
    COPY(R.drawable.rc_material_content_copy),
    LOCK(R.drawable.rc_material_lock),
    HISTORY(R.drawable.rc_material_history),
    WEB(R.drawable.rc_material_language),
    HOME(R.drawable.rc_control_home),
    SCRIPTS(R.drawable.rc_scripts),
    SETTINGS(R.drawable.rc_material_settings),
}
