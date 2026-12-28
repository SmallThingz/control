package app.smallthingz.mcp.provider;

import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.SystemClock;
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContextImpl;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public abstract class ProviderTestFixture {
    Context app;
    Grants grants;
    McpCaller caller;

    @Before public void openStore() {
        app = RuntimeEnvironment.getApplication();
        grants = Grants.get(app);
        caller = installCaller("example.first", 17231);
    }

    McpCaller installCaller(String name, int uid) {
        PackageInfo pkg = new PackageInfo();
        pkg.packageName = name;
        pkg.applicationInfo = new ApplicationInfo();
        pkg.applicationInfo.packageName = name;
        pkg.applicationInfo.uid = uid;
        pkg.applicationInfo.enabled = true;
        pkg.applicationInfo.nonLocalizedLabel = name;
        pkg.firstInstallTime = 120000L;
        pkg.signingInfo = new SigningInfo();
        shadowOf(pkg.signingInfo).setSignatures(new Signature[]{new Signature(new byte[]{1, 7, 4})});
        ShadowPackageManager pm = shadowOf(app.getPackageManager());
        pm.installPackage(pkg);
        pm.setPackagesForUid(uid, name);
        return McpCaller.resolve(app, uid);
    }

    // Drop the process-local store and tool catalogs while keeping the SQLite file.
    @After public void forgetProcess() {
        grants.close();
        ReflectionHelpers.setStaticField(Grants.class, "instance", null);
        Map<?, ?> catalogs = ReflectionHelpers.getStaticField(McpProviderService.class, "CATALOGS");
        catalogs.clear();
        Map<?, ?> live = ReflectionHelpers.getStaticField(McpProviderService.class, "LIVE_SERVICES");
        live.clear();
    }

    void reopenStore() {
        forgetProcess();
        grants = Grants.get(app);
    }

    String initialize(Class<? extends McpProviderService> service, Collection<McpTool> tools) {
        McpProviderService.initialize(app, service, tools);
        return new ComponentName(app, service).flattenToString();
    }

    Grants.Pending current(Grants.Pending p) {
        return grants.current(p.service, p.caller.key(), p.revision, p.activity, app);
    }

    void connectConsentActivity(ComponentName provider, IBinder binder) {
        ShadowPackageManager pm = shadowOf(app.getPackageManager());
        ServiceInfo info = pm.addServiceIfNotPresent(provider);
        info.processName = Application.getProcessName();
        pm.addOrUpdateService(info);
        Intent bind = new Intent(McpProviderService.ACTION).setComponent(provider);
        var application = shadowOf((Application) app);
        application.setBindServiceCallsOnServiceConnectedDirectly(true);
        application.setComponentNameAndServiceForBindServiceForIntent(bind, provider, binder);
    }

    @Implements(className = "android.app.ContextImpl", isInAndroidSdk = false)
    public static class DeferredConsentBind extends ShadowContextImpl {
        static ComponentName provider;
        static ServiceConnection connection;

        @Implementation protected boolean bindService(Intent intent, ServiceConnection client, int flags) {
            if (provider == null || !provider.equals(intent.getComponent())) return super.bindService(intent, client, flags);
            assertEquals(McpProviderService.ACTION, intent.getAction());
            assertTrue((flags & Context.BIND_AUTO_CREATE) != 0);
            assertNull(connection);
            connection = client;
            return true;
        }

        @Implementation protected void unbindService(ServiceConnection client) {
            if (client == connection) connection = null;
            else super.unbindService(client);
        }

        @Resetter public static void resetDeferredBinding() {
            provider = null;
            connection = null;
        }
    }

    Intent consentIntent(Grants.Pending p) {
        return new Intent(app, McpConsentActivity.class).setData(new Uri.Builder()
                .scheme("android-mcp-consent").authority(app.getPackageName())
                .appendPath(p.service).appendPath(p.caller.key()).appendPath(Long.toString(p.revision)).build());
    }

    void assertSameOffer(Grants.Pending expected, Grants.Pending actual) {
        assertEquals(expected.revision, actual.revision);
        assertEquals(expected.service, actual.service);
        assertEquals(expected.activity, actual.activity);
        assertEquals(expected.caller.key(), actual.caller.key());
        assertEquals(expected.scopes, actual.scopes);
        assertEquals(expected.fingerprints, actual.fingerprints);
    }

    Grants.Pending issue(String service, McpCaller who, Collection<McpTool> tools) {
        return grants.issue(service, McpConsentActivity.class.getName(), who, tools);
    }

    Grants.Pending approve(String service, McpCaller who, McpTool tool) throws Exception {
        Grants.Pending pending = issue(service, who, Collections.singletonList(tool));
        grants.approve(pending, Collections.singleton(tool.name), app);
        return pending;
    }

    static JSONObject params() throws Exception {
        return new JSONObject().put("_meta", new JSONObject()
                .put("io.modelcontextprotocol/protocolVersion", Rpc.VERSION)
                .put("io.modelcontextprotocol/clientCapabilities", new JSONObject())
                .put("io.modelcontextprotocol/clientInfo", new JSONObject().put("name", "fixture").put("version", "1")));
    }

    static String request(String method, JSONObject params) throws Exception {
        return new JSONObject().put("id", "fixture-1").put("jsonrpc", "2.0")
                .put("method", method).put("params", params).toString();
    }

    McpCall liveCall() {
        return new McpCall(caller, SystemClock.elapsedRealtime() + 5000L, () -> {});
    }

    static final class Reply extends IAndroidMcpCallback.Stub {
        private final CountDownLatch delivered = new CountDownLatch(1);
        int status = -1;
        String message;
        PendingIntent consent;

        @Override public void complete(int status, String message, PendingIntent consent) {
            this.status = status;
            this.message = message;
            this.consent = consent;
            delivered.countDown();
        }

        void await() throws InterruptedException {
            assertTrue("Provider did not deliver its callback", delivered.await(5, TimeUnit.SECONDS));
        }
    }
}
