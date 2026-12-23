package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginDetailBackTest {
    @Test fun homeActionsFinishAtTheirEntryPage() {
        for (page in PluginActionPage.entries) {
            assertEquals(page, PluginActionPage.fromWireName(page.wireName))
            assertEquals(PluginDetailBack.FINISH, pluginDetailBack(page.wireName, false, page))
        }
        assertNull(PluginActionPage.fromWireName("delete"))
    }

    @Test fun openedFileReturnsToFileListBeforeLeavingHomeAction() {
        assertEquals(PluginDetailBack.FILE_LIST, pluginDetailBack("files", true, PluginActionPage.FILES))
        assertEquals(PluginDetailBack.FINISH, pluginDetailBack("files", false, PluginActionPage.FILES))
    }

    @Test fun actionsFromDetailsRetainTheDetailBackStack() {
        assertEquals(PluginDetailBack.FILE_LIST, pluginDetailBack("files", true, null))
        assertEquals(PluginDetailBack.PREVIOUS_PAGE, pluginDetailBack("files", false, null))
        assertEquals(PluginDetailBack.PREVIOUS_PAGE, pluginDetailBack("logs", false, null))
        assertEquals(PluginDetailBack.FINISH, pluginDetailBack("detail", false, null))
    }
}
