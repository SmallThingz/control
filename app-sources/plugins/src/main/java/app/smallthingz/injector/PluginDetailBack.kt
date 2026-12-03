package app.smallthingz.injector

internal enum class PluginActionPage(val wireName: String) {
    FILES("files"), LOGS("logs");

    companion object {
        fun fromWireName(name: String?) = entries.firstOrNull { it.wireName == name }
    }
}

internal enum class PluginDetailBack { FILE_LIST, PREVIOUS_PAGE, FINISH }

internal fun pluginDetailBack(page: String, fileOpen: Boolean, homeAction: PluginActionPage?): PluginDetailBack =
    when {
        page == PluginActionPage.FILES.wireName && fileOpen -> PluginDetailBack.FILE_LIST
        page == "detail" || page == homeAction?.wireName -> PluginDetailBack.FINISH
        else -> PluginDetailBack.PREVIOUS_PAGE
    }
