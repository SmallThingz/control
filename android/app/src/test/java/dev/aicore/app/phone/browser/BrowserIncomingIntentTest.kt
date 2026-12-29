package dev.aicore.app.phone.browser

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserIncomingIntentTest {
    private fun untrusted(raw: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(raw)).apply {
        putExtra("synthetic-extra", "hidden-sample")
        putExtra("synthetic-nested", Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/hidden")))
        clipData = ClipData.newPlainText("synthetic", "hidden-clip")
        selector = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/selector"))
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test fun sensitiveMalformedAndUnsupportedUseFreshEmptyActionView() {
        val google = "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&client_id=fixture&redirect_uri=fixture"
        val bad = google + "%GG"
        val unsupported = "fixture.invalid://callback?code=synthetic"
        val localhost = "http://localhost:32123/?code=synthetic"
        listOf(google to google, bad to null, unsupported to null, localhost to null).forEach { (raw, normalized) ->
            val source = untrusted(raw)
            val kept = retainedBrowserIntent(source, normalized)
            assertNotSame(source, kept)
            assertEquals(Intent.ACTION_VIEW, kept.action)
            assertNull(kept.data)
            assertNull(kept.extras)
            assertNull(kept.clipData)
            assertNull(kept.selector)
            assertEquals(0, kept.flags)
        }
    }

    @Test fun exportedLinkActivityRejectsCallbackAndInsecureAuthorizationBeforeForwarding() {
        val google = "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&client_id=fixture&redirect_uri=fixture"
        val callback = "http://localhost:32123/?code=synthetic&state=state"
        val fragment = "http://localhost:32123/#access_token=synthetic"
        listOf(google.replace("https://", "http://"), callback, callback.replace("http://", "https://"),
            fragment, fragment.replace("http://", "https://"), google + "%GG").forEach { raw ->
            val activity = Robolectric.buildActivity(BrowserLinkActivity::class.java, untrusted(raw)).create().get()
            assertNull(shadowOf(activity).nextStartedActivity)
            assertNull(activity.intent.data)
            assertNull(activity.intent.extras)
            assertNull(activity.intent.clipData)
            assertNull(activity.intent.selector)
        }
        val activity = Robolectric.buildActivity(BrowserLinkActivity::class.java, untrusted(google)).create().get()
        val forwarded = shadowOf(activity).nextStartedActivity
        assertEquals(google, forwarded.dataString)
        assertNull(forwarded.extras)
        assertNull(forwarded.clipData)
        assertNull(forwarded.selector)
        assertNull(activity.intent.data)
    }

    @Test fun ordinaryAdmittedIntentIsUnchanged() {
        val ordinary = "https://example.invalid/article"
        val source = untrusted(ordinary)
        assertSame(source, retainedBrowserIntent(source, ordinary))
    }
    @Test fun exactRetainedResponseCannotRetainIncomingAndroidIntentOrExtras() {
        val state="Owned_Intent_Synthetic_123456789"
        val initial="https://identity.example.test/oauth/authorize?response_type=code&client_id=owned" +
            "&redirect_uri=http%3A%2F%2Flocalhost%3A41234%2Fowned%2Fcallback&state=$state" +
            "&code_challenge=${"x".repeat(43)}&code_challenge_method=S256"
        val owner=BrowserOAuthLoopback().also { assertTrue(it.arm(initial,1,incoming=true)) }
        val wrong="https://localhost/owned/callback?code=synthetic&state=$state"
        val source=untrusted(wrong)
        val normalized=browserLink(wrong)
        val denied=BrowserIncomingLink.matchesRetainedResponse(wrong,normalized) { owner.refusesRendererResponse(it,2) }
        assertTrue(denied)
        assertNull(BrowserIncomingLink.receive(wrong,normalized,2,denied))
        val kept=retainedBrowserIntent(source,normalized,denied)
        assertNotSame(source,kept)
        assertEquals(Intent.ACTION_VIEW,kept.action)
        assertNull(kept.data);assertNull(kept.extras);assertNull(kept.clipData);assertNull(kept.selector)
        assertEquals(0,kept.flags)
        val ordinary="https://localhost/health?code=diagnostic"
        val diagnostic=untrusted(ordinary)
        assertFalse(BrowserIncomingLink.matchesRetainedResponse(ordinary,ordinary) { owner.refusesRendererResponse(it,2) })
        assertSame(diagnostic,retainedBrowserIntent(diagnostic,ordinary,false))
    }
}
