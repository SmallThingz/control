package dev.aicore.app.phone.browser

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserExternalDownloadLinkTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun request(address: String) = BrowserDownloadRequest.from(
        address, "synthetic-user-agent", null, "application/octet-stream", "https://fixture.invalid/page")!!
    private fun handler(intent: Intent, pkg: String, exported: Boolean = true, enabled: Boolean = true): ComponentName {
        val name = "$pkg.Download"
        val app = ApplicationInfo().apply {
            packageName = pkg
            this.enabled = true
            nonLocalizedLabel = pkg
        }
        val activity = ActivityInfo().apply {
            packageName = pkg
            this.name = name
            this.exported = exported
            this.enabled = enabled
            applicationInfo = app
            nonLocalizedLabel = pkg
        }
        val shadow = shadowOf(context.packageManager)
        // addOrUpdateActivity creates the package and initializes the shadow's
        // actual activity-filter table; preinstalling a package with this activity skips that initialization.
        shadow.addOrUpdateActivity(activity)
        // Real Android filter semantics, rather than ShadowPackageManager's
        // override map whose Intent comparison can coalesce MIME and URL-only probes.
        val filter = IntentFilter(intent.action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            intent.data?.scheme?.let(::addDataScheme)
            intent.type?.let(::addDataType)
        }
        shadow.addIntentFilterForActivity(ComponentName(pkg, name), filter)
        return ComponentName(pkg, name)
    }

    @Test fun typedResolverChoiceGetsExactUrlAndNoBrowserSecrets() {
        val url = "https://fixture.invalid/file.bin?signature=abc%2Fdef&part=2"
        val review = BrowserExternalDownloadLink.from(request(url))!!
        assertTrue(review.hasQuery)
        assertTrue(review.reviewDetail("No login/session data").contains(url))
        val typed = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "application/octet-stream")
        val component = handler(typed, "fixture.downloader")
        handler(typed, "fixture.unexported", exported = false)
        handler(typed, "fixture.disabled", enabled = false)
        handler(typed, context.packageName)
        val choices = review.targets(context)
        val target = choices.single { it.component == component }
        assertFalse(choices.any { it.component.packageName in setOf("fixture.unexported", "fixture.disabled", context.packageName) })
        assertEquals(BrowserExternalDownloadLink.Protocol.TYPED_VIEW, target.protocol)
        assertNull(review.reviewedIntent(context, target, url + "x") { true })
        val intent = review.reviewedIntent(context, target, url) { true }!!
        assertEquals(component, intent.component)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/octet-stream", intent.type)
        assertEquals(url, intent.dataString)
        assertNull(intent.extras); assertNull(intent.clipData); assertEquals(0, intent.flags)
        assertNull(intent.selector)
        assertNull(review.reviewedIntent(context, target, url) { true })
    }

    @Test fun urlAndTextProtocolsAreSeparatelyDiscoveredAndExplicitlyChosen() {
        val url = "https://fixture.invalid/file.bin"
        val link = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        val urlComponent = handler(link, "fixture.url")
        val textComponent = handler(share, "fixture.text")
        val review = BrowserExternalDownloadLink.from(request(url))!!
        val targets = review.targets(context)
        val urlTarget = targets.single { it.component == urlComponent }
        val textTarget = targets.single { it.component == textComponent }
        assertEquals(BrowserExternalDownloadLink.Protocol.URL_VIEW, urlTarget.protocol)
        assertEquals(BrowserExternalDownloadLink.Protocol.TEXT_SEND, textTarget.protocol)
        val intent = review.reviewedIntent(context, textTarget, url) { true }!!
        assertEquals(textComponent, intent.component)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals(url, intent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(setOf(Intent.EXTRA_TEXT), intent.extras!!.keySet())
        assertNull(intent.data); assertNull(intent.clipData); assertEquals(0, intent.flags)
        val viewReview = BrowserExternalDownloadLink.from(request(url))!!
        val viewIntent = viewReview.reviewedIntent(context, urlTarget, url) { true }!!
        assertEquals(url, viewIntent.dataString)
        assertNull(viewIntent.type); assertNull(viewIntent.extras)
    }

    @Test fun ordinaryWebViewRequestRetainsActualExternalMethodDiscovery() {
        val url="https://fixture.invalid/file.bin"
        val typed=Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url),"application/octet-stream")
        val component=handler(typed,"fixture.downloader")
        val external=BrowserExternalDownloadLink.from(request(url))!!
        var discovery=0;var builtIn=0;var choose=0
        fun route(entry:BrowserDownloadEntry) = routeBrowserDownloadMenu(entry,
            { discovery++;external.targets(context).any { it.component==component } },
            { builtIn++ }, { choose++ })
        route(BrowserDownloadEntry.WEBVIEW)
        assertEquals(1,discovery)
        assertEquals(1,choose)
        assertEquals(0,builtIn)
        route(BrowserDownloadEntry.CONTEXT_LINK)
        assertEquals(1,discovery) // no second discovery for a chosen built-in row
        assertEquals(1,choose)
        assertEquals(1,builtIn)
        shadowOf(context.packageManager).removePackage(component.packageName)
        route(BrowserDownloadEntry.WEBVIEW)
        assertEquals(2,discovery)
        assertEquals(1,choose)
        assertEquals(2,builtIn)
    }

    @Test fun staleOwnerOrMissingExactHandlerCannotDispatch() {
        val url = "https://fixture.invalid/file.bin"
        val typed = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "application/octet-stream")
        val component = handler(typed, "fixture.downloader")
        val stale = BrowserExternalDownloadLink.from(request(url))!!
        val target = stale.targets(context).single { it.component == component }
        assertNull(stale.reviewedIntent(context, target, url) { false })
        assertNull(stale.reviewedIntent(context, target, url) { true })
        val fresh = BrowserExternalDownloadLink.from(request(url))!!
        shadowOf(context.packageManager).removePackage(component.packageName)
        assertNull(fresh.reviewedIntent(context, target, url) { true })
    }

    @Test fun credentialCallbacksAndCleartextAreNotExported() {
        assertNull(BrowserExternalDownloadLink.from(request("https://fixture.invalid/file?access_token=secret")))
        assertNull(BrowserExternalDownloadLink.from(request("https://fixture.invalid/file?code=one&state=two")))
        assertNull(BrowserExternalDownloadLink.from(request("http://fixture.invalid/file")))
    }

    @Test fun wildcardManagerPrecedesShareAppsAndSurvivesReopeningPreferences() {
        val url = "https://fixture.invalid/file.bin?part=3"
        val component = handler(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "*/*"),
            "com.linroid.ketch.app")
        handler(Intent(Intent.ACTION_SEND).setType("text/plain"), "aaa.chat")
        val choices = BrowserExternalDownloadLink.installedTargets(context)
        assertEquals(component, choices.first().component)
        val preferences = context.getSharedPreferences("download-test", Context.MODE_PRIVATE)
        BrowserDownloadPreference(preferences).use(choices.first())
        val reopened = BrowserDownloadPreference(preferences)
        val handoff = BrowserExternalDownloadLink.from(request(url))!!
        val target = requireNotNull(reopened.resolve(handoff.targets(context)))
        val intent = requireNotNull(handoff.reviewedIntent(context, target, url) { true })
        assertEquals(component, intent.component)
        assertEquals(url, intent.dataString)
        assertEquals("application/octet-stream", intent.type)
        assertNull(intent.extras)
        assertNull(reopened.resolve(choices.filterNot { it.component == component }))
        assertFalse(preferences.all.toString().contains("https://"))
        reopened.useControl()
        assertTrue(reopened.builtIn)
        assertNull(reopened.component)
        reopened.ask()
        assertFalse(reopened.builtIn)
        assertNull(reopened.component)
    }

    @Test fun shareIsPlainTextAndContainsOnlyTheExplicitLink() {
        val address = "https://fixture.invalid/report?a=1#summary"
        val intent = requireNotNull(browserShareLinkIntent(address))
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals(address, intent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(setOf(Intent.EXTRA_TEXT), intent.extras!!.keySet())
        assertNull(intent.data)
        assertNull(intent.clipData)
        assertEquals(0, intent.flags)
        assertNull(browserShareLinkIntent("https://fixture.invalid/callback?code=1&state=2"))
        assertNull(browserShareLinkIntent("file:///private"))
    }
}
