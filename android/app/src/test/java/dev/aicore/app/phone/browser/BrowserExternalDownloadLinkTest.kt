package dev.aicore.app.phone.browser

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.net.Uri
import dev.aicore.app.R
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

    @Test fun defaultDownloadLabelAndSelectionRequireTheExactCurrentHandler() {
        val url = Uri.parse("https://fixture.invalid/download")
        val component = handler(Intent(Intent.ACTION_VIEW).setDataAndType(url, "application/octet-stream"),
            "fixture.saved.downloader")
        val choices = BrowserExternalDownloadLink.installedTargets(context)
        val target = choices.single { it.component == component }
        val preferences = context.getSharedPreferences("download-preference-exact", Context.MODE_PRIVATE)
        val preference = BrowserDownloadPreference(preferences)
        val ask = context.getString(R.string.browser_download_ask)
        assertEquals(ask, preference.label(context))
        assertTrue(preference.useInstalled(context, target))
        assertEquals(target.label, preference.label(context))
        assertEquals(component, preference.component)
        assertFalse(preference.useInstalled(context, target.copy(protocol = BrowserExternalDownloadLink.Protocol.TEXT_SEND)))
        assertEquals(component, preference.component)
        // Package stays installed and readable but the selected activity no longer exists.
        shadowOf(context.packageManager).removeActivity(component)
        assertEquals(component.packageName, context.packageManager.getApplicationInfo(component.packageName, 0).packageName)
        assertEquals(ask, preference.label(context))
        assertEquals(component, preference.component) // a display fallback is not a destructive migration.
        assertFalse(preference.useInstalled(context, target))
        assertEquals(component, preference.component)
        preference.useControl()
        assertEquals(context.getString(R.string.browser_download_builtin), preference.label(context))
        assertFalse(preference.useInstalled(context, target))
        assertTrue(preference.builtIn)
        preference.ask()
        assertEquals(ask, preference.label(context))
        assertNull(preference.component)
    }

    @Test fun configuredManagerDispatchesDirectlyOnceAndRechecksEachRealRequest() {
        val url = "https://fixture.invalid/file.bin?signature=abc%2Fdef"
        val component = handler(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "application/octet-stream"),
            "fixture.configured.downloader")
        val preference = BrowserDownloadPreference(context.getSharedPreferences("direct-handler", Context.MODE_PRIVATE))
        val target = BrowserExternalDownloadLink.from(request(url))!!.targets(context).single { it.component == component }
        assertTrue(preference.useInstalled(context, target))
        val dispatched = mutableListOf<Intent>()
        val link = BrowserExternalDownloadLink.from(request(url))!!
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.STARTED,
            link.dispatchConfigured(context, requireNotNull(preference.component), { true }, dispatched::add))
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.RETIRED,
            link.dispatchConfigured(context, component, { true }, dispatched::add))
        val intent = dispatched.single()
        assertEquals(component, intent.component)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(url, intent.dataString)
        assertEquals("application/octet-stream", intent.type)
        assertNull(intent.extras); assertNull(intent.clipData); assertNull(intent.selector); assertEquals(0, intent.flags)
        var checks = 0
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.RETIRED,
            BrowserExternalDownloadLink.from(request(url))!!.dispatchConfigured(context, component,
                { ++checks == 1 }, dispatched::add))
        assertEquals(1, dispatched.size)
        shadowOf(context.packageManager).removeActivity(component)
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.MISSING,
            BrowserExternalDownloadLink.from(request(url))!!.dispatchConfigured(context, component, { true }, dispatched::add))
        assertEquals(component, preference.component)
        assertEquals(1, dispatched.size)
    }

    @Test fun configuredManagerLaunchFailureDoesNotRetryOrPickAnotherApp() {
        val url = "https://fixture.invalid/file.bin"
        val typed = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "application/octet-stream")
        val selected = handler(typed, "fixture.failed.downloader")
        handler(typed, "fixture.other.downloader")
        val link = BrowserExternalDownloadLink.from(request(url))!!
        var attempts = 0
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.FAILED,
            link.dispatchConfigured(context, selected, { true }) {
                assertEquals(selected, it.component)
                attempts++
                throw android.content.ActivityNotFoundException("removed")
            })
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.RETIRED,
            link.dispatchConfigured(context, selected, { true }) { attempts++ })
        assertEquals(1, attempts)
    }

    @Test fun selectedMyDlReceivesOnlyMeaningfulSanitizedFilenameWithoutSecrets() {
        val url = "https://fixture.invalid/"
        val typed = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "application/octet-stream")
        val target = handler(typed, "app.itsmesamey.mydl")
        val direct = mutableListOf<Intent>()
        val named = requireNotNull(BrowserDownloadRequest.from(url, "private-agent",
            "attachment; filename=\"../../report?.pdf\"", "application/octet-stream",
            "https://fixture.invalid/page"))
        assertEquals("report_.pdf", named.name)
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.STARTED,
            BrowserExternalDownloadLink.from(named)!!.dispatchConfigured(context, target, { true }, direct::add))
        assertEquals(target, direct.single().component)
        assertEquals("report_.pdf", direct.single().getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(setOf(Intent.EXTRA_TITLE), direct.single().extras!!.keySet())
        assertNull(direct.single().clipData); assertNull(direct.single().selector); assertEquals(0, direct.single().flags)
        val generic = BrowserExternalDownloadLink.from(request(url))!!
        assertEquals(BrowserExternalDownloadLink.ConfiguredDispatch.STARTED,
            generic.dispatchConfigured(context, target, { true }, direct::add))
        assertNull(direct.last().extras)
    }

    @Test fun chooserUsesActualApplicationIconWithoutChangingHandlerIdentity() {
        val url = Uri.parse("https://fixture.invalid/download")
        val component = handler(Intent(Intent.ACTION_VIEW).setDataAndType(url, "application/octet-stream"),
            "fixture.art.downloader")
        val icon = android.graphics.drawable.ColorDrawable(android.graphics.Color.MAGENTA)
        shadowOf(context.packageManager).setApplicationIcon(component.packageName, icon)
        val target = BrowserExternalDownloadLink.installedTargets(context).single { it.component == component }
        assertSame(icon, target.applicationIcon(context))
        assertEquals(BrowserExternalDownloadLink.Protocol.TYPED_VIEW, target.protocol)
    }

    @Suppress("DEPRECATION")
    @Test fun onePageShareChooserRetainsExplicitBrowserHandoffWithoutSecrets() {
        val browser = handler(Intent(Intent.ACTION_VIEW, Uri.parse("https://fixture.invalid/")), "fixture.web.browser")
        shadowOf(context.packageManager).addIntentFilterForActivity(browser, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
        })
        val address = "https://fixture.invalid/report?a=1#summary"
        val chooser = requireNotNull(browserPageShareChooser(context, address))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val share = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals("text/plain", share.type)
        assertEquals(address, share.getStringExtra(Intent.EXTRA_TEXT))
        val choices = requireNotNull(chooser.getParcelableArrayExtra(Intent.EXTRA_ALTERNATE_INTENTS)).filterIsInstance<Intent>()
        val browserIntent = choices.single { it.component == browser }
        assertEquals(Intent.ACTION_VIEW, browserIntent.action)
        assertEquals(address, browserIntent.dataString)
        assertNull(browserIntent.extras)
        assertNull(browserIntent.clipData)
        assertEquals(0, browserIntent.flags)
        assertNull(browserPageShareChooser(context, "https://user:secret@fixture.invalid/"))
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
