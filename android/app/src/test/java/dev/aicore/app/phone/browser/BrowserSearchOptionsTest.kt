package dev.aicore.app.phone.browser
import android.app.Application
import android.content.Context
import dev.aicore.app.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import smallthingz.ui.common.DropdownContent
@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class, manifest=Config.NONE, sdk=[35])
class BrowserSearchOptionsTest {
    private val context: Context get()=RuntimeEnvironment.getApplication()
    private val options=listOf(
        BrowserSearchEngine.BRAVE to ("Brave" to R.string.browser_search_brave),
        BrowserSearchEngine.DUCKDUCKGO to ("DuckDuckGo" to R.string.browser_search_duckduckgo),
        BrowserSearchEngine.GOOGLE to ("Google" to R.string.browser_search_google),
        BrowserSearchEngine.BING to ("Bing" to R.string.browser_search_bing),
        BrowserSearchEngine.STARTPAGE to ("Startpage" to R.string.browser_search_startpage),
        BrowserSearchEngine.ECOSIA to ("Ecosia" to R.string.browser_search_ecosia),
        BrowserSearchEngine.MOJEEK to ("Mojeek" to R.string.browser_search_mojeek),
    )
    @Test fun actualLocalizedCatalogOrderSelectedAndAllSevenLabels() {
        assertEquals(options.map{it.first},BrowserSearchEngine.entries)
        for ((engine,_) in options) {
            val choice:DropdownContent<BrowserSearchEngine> = context.searchOptions(engine)
            assertEquals(context.getString(R.string.browser_search_engine),choice.label)
            assertSame(engine,choice.selected)
            assertEquals(options.map{it.first},choice.options)
            for ((option,presentation) in options) {
                assertEquals(presentation.first,context.getString(presentation.second))
                assertEquals(presentation.first,choice.optionLabel(option))
                assertEquals(context.packageName,context.resources.getResourcePackageName(presentation.second))
            }
        }
    }
    @Test fun existingSettingsRoundTripAllStableEngineIdsAndDefault() {
        val preferences=context.getSharedPreferences("synthetic-search-options",Context.MODE_PRIVATE)
        assertTrue(preferences.edit().clear().commit())
        fun read()=BrowserContentSettings.read(preferences::getBoolean){preferences.getString(it,null)}
        assertSame(BrowserSearchEngine.BRAVE,read().searchEngine)
        for ((engine,_) in options) {
            val saved=BrowserContentSettings(javaScript=false,blockAds=false,searchEngine=engine)
            val edit=preferences.edit()
            saved.write({k,v->edit.putBoolean(k,v)},{k,v->edit.putString(k,v)})
            assertTrue(edit.commit())
            assertEquals(engine.name,preferences.getString("search_engine",null))
            assertEquals(saved,read())
            assertSame(engine,context.searchOptions(read().searchEngine).selected)
        }
        assertTrue(preferences.edit().putString("search_engine","UNKNOWN_SYNTHETIC").commit())
        assertSame(BrowserSearchEngine.BRAVE,read().searchEngine)
    }
    @Test fun selectionDraftDoesNotApplyOtherSettingsOrPublishOnDiscard() {
        val saved=BrowserContentSettings(searchEngine=BrowserSearchEngine.GOOGLE)
        val draft=BrowserContentDraft(saved)
        draft.pending=draft.pending.copy(searchEngine=BrowserSearchEngine.MOJEEK)
        assertTrue(draft.isDirty)
        assertEquals(saved,draft.saved)
        assertEquals(saved.copy(searchEngine=BrowserSearchEngine.MOJEEK),draft.pending)
        draft.discard()
        assertFalse(draft.isDirty);assertEquals(saved,draft.pending)
        draft.pending=draft.pending.copy(searchEngine=BrowserSearchEngine.ECOSIA)
        draft.applied()
        assertFalse(draft.isDirty)
        assertEquals(saved.copy(searchEngine=BrowserSearchEngine.ECOSIA),draft.saved)
    }
}
