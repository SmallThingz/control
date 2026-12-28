package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.TextView;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

public class ProviderGranularConsentTest extends ProviderTestFixture {
    private static final McpResourceScope FIRST = new McpResourceScope("incarnation-a", "Example account A", "1");
    private static final McpResourceScope SECOND = new McpResourceScope("incarnation-b", "Example account B", "1");
    private static volatile List<McpResourceScope> available = List.of(FIRST, SECOND);
    private static final AtomicInteger effects = new AtomicInteger();
    private static final AtomicInteger inventoryReads = new AtomicInteger();
    private static volatile CountDownLatch inventoryEntered, inventoryGate;

    private static final McpTool READ = McpTool.action("read", "Read selected account", "2",
            McpInputs.none().string("account", "Account ID"), (call, args) -> {
                call.requireResource(args.string("account"));
                effects.incrementAndGet();
                return McpTool.text("read");
            });
    private static final McpTool WRITE = McpTool.action("write", "Write selected account", "2",
            McpInputs.none().string("account", "Account ID"), (call, args) -> {
                call.requireResource(args.string("account"));
                effects.incrementAndGet();
                return McpTool.text("write");
            });

    public static class Accounts extends McpProviderService {
        @Override protected Collection<McpTool> registeredTools() { return List.of(READ, WRITE); }
        @Override protected boolean requiresResourceSelection() { return true; }
        @Override protected Collection<McpResourceScope> registeredResources() {
            inventoryReads.incrementAndGet();
            CountDownLatch gate = inventoryGate;
            if (gate != null) {
                inventoryEntered.countDown();
                try {
                    if (!gate.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Synthetic inventory timeout");
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            }
            if (available == null) throw new IllegalStateException("Synthetic inventory temporarily unavailable");
            return available;
        }
    }

    private static TextView text(View view, String name) {
        if (view instanceof TextView label && name.contentEquals(label.getText())) return label;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            TextView match = text(group.getChildAt(i), name);
            if (match != null) return match;
        }
        return null;
    }

    @Test public void realConsentSelectsOnlyToolAndAccountAndNeverRevivesRemovedAccount() throws Exception {
        available = List.of(FIRST, SECOND);
        effects.set(0);
        inventoryReads.set(0);
        ServiceController<Accounts> serviceOwner = Robolectric.buildService(Accounts.class).create();
        assertEquals("Service startup must not load encrypted account metadata",0,inventoryReads.get());
        ComponentName component = new ComponentName(app, Accounts.class);
        String service = component.flattenToString();
        var binder = IAndroidMcpProvider.Stub.asInterface(
                serviceOwner.get().onBind(new Intent(McpProviderService.ACTION)));
        connectConsentActivity(component, binder.asBinder());
        int previous = Binder.getCallingUid();
        ActivityController<McpConsentActivity> ui = null;
        try {
            Grants.Pending offer = grants.issue(service, McpConsentActivity.class.getName(),
                    caller, List.of(READ, WRITE), available);
            assertThrows(SecurityException.class, () -> grants.approve(offer,List.of(READ.name),app));
            assertThrows(SecurityException.class, () -> grants.approve(offer,List.of(McpResourceScope.key(FIRST.id)),app));
            inventoryEntered = new CountDownLatch(1);
            inventoryGate = new CountDownLatch(1);
            ui = Robolectric.buildActivity(McpConsentActivity.class, consentIntent(offer))
                    .setup().visible().windowFocusChanged(true);
            View decor = ui.get().getWindow().getDecorView();
            assertTrue("Resource loading must start off the main thread", inventoryEntered.await(2,TimeUnit.SECONDS));
            assertNull("No Allow until resource metadata is authoritative",
                    text(decor, ui.get().getString(R.string.mcp_consent_allow)));
            inventoryGate.countDown();
            inventoryGate = null;
            awaitMain(() -> text(decor, READ.scope) != null);
            CheckBox read = CheckBox.class.cast(text(decor, READ.scope));
            CheckBox write = CheckBox.class.cast(text(decor, WRITE.scope));
            CheckBox first = CheckBox.class.cast(text(decor, FIRST.label));
            CheckBox second = CheckBox.class.cast(text(decor, SECOND.label));
            Button allow = Button.class.cast(text(decor, ui.get().getString(R.string.mcp_consent_allow)));
            for (CheckBox row : List.of(read, write, first, second)) assertFalse(row.isChecked());
            assertFalse(allow.isEnabled());
            read.performClick();
            assertTrue(read.isChecked());
            assertFalse(allow.isEnabled());
            first.performClick();
            assertTrue(first.isChecked());
            assertTrue(allow.isEnabled());
            assertTrue(allow.performClick());
            McpConsentActivity consent = ui.get();
            awaitMain(consent::isFinishing);
            assertEquals(Activity.RESULT_OK, shadowOf(consent).getResultCode());
            Grants.State grant = grants.read(service, caller);
            assertTrue(grant.permits(READ));
            assertFalse(grant.permits(WRITE));
            McpApproval inventory = McpProviderService.approvedClients(app, Accounts.class).get(0);
            assertEquals(List.of(READ.name), inventory.scopeNames);
            assertEquals(List.of(FIRST.id), inventory.resourceNames);

            ShadowBinder.setCallingUid(caller.uid);
            Reply listed = new Reply();
            binder.rpc(request("tools/list", params()), listed);
            listed.await();
            assertEquals(0, listed.status);
            var rows = new JSONObject(listed.message).getJSONObject("result").getJSONArray("tools");
            assertEquals(1, rows.length());
            assertEquals(READ.name, rows.getJSONObject(0).getString("name"));

            Reply denied = execute(binder, READ.name, SECOND.id);
            assertEquals(2, denied.status);
            assertEquals(0, effects.get());
            Reply allowed = execute(binder, READ.name, FIRST.id);
            assertEquals(0, allowed.status);
            assertEquals(1, effects.get());
            Reply unapproved = execute(binder, WRITE.name, FIRST.id);
            assertEquals(0, unapproved.status);
            assertTrue(new JSONObject(unapproved.message).has("error"));
            assertEquals(1, effects.get());

            // Replacement account with the same visible label is a new enrollment.
            available = List.of(new McpResourceScope("incarnation-c", FIRST.label, "1"), SECOND);
            Reply removed = execute(binder, READ.name, FIRST.id);
            assertEquals(1, removed.status);
            assertEquals(1, effects.get());
        } finally {
            ShadowBinder.setCallingUid(previous);
            if (inventoryGate != null) inventoryGate.countDown();
            inventoryGate = null;
            inventoryEntered = null;
            if (ui != null) ui.pause().stop().destroy();
            serviceOwner.destroy();
        }
    }

    @Test public void removingOneOfTwoAccountsDoesNotWidenTheSurvivingGrant() throws Exception {
        available = List.of(FIRST, SECOND);
        effects.set(0);
        ServiceController<Accounts> owner = Robolectric.buildService(Accounts.class).create();
        String service = new ComponentName(app, Accounts.class).flattenToString();
        var binder = IAndroidMcpProvider.Stub.asInterface(owner.get().onBind(new Intent(McpProviderService.ACTION)));
        int previous = Binder.getCallingUid();
        try {
            Grants.Pending offer = grants.issue(service, McpConsentActivity.class.getName(),
                    caller, List.of(READ, WRITE), available);
            grants.approve(offer, List.of(READ.name, McpResourceScope.key(FIRST.id),
                    McpResourceScope.key(SECOND.id)), app);
            available = List.of(SECOND, new McpResourceScope("incarnation-new", FIRST.label, "1"));
            ShadowBinder.setCallingUid(caller.uid);
            Reply a = execute(binder, READ.name, FIRST.id);
            assertEquals(2, a.status);
            Reply replacement = execute(binder, READ.name, "incarnation-new");
            assertEquals(2, replacement.status);
            Reply b = execute(binder, READ.name, SECOND.id);
            assertEquals(0, b.status);
            assertEquals(1, effects.get());
        } finally {
            ShadowBinder.setCallingUid(previous);
            owner.destroy();
        }
    }

    @Test public void staleResourceOfferCannotApproveAfterAccountChange() throws Exception {
        available = List.of(FIRST, SECOND);
        ServiceController<Accounts> owner = Robolectric.buildService(Accounts.class).create();
        String service = new ComponentName(app, Accounts.class).flattenToString();
        try {
            Grants.Pending stale = grants.issue(service, McpConsentActivity.class.getName(),
                    caller, List.of(READ, WRITE), available);
            available = List.of(SECOND);
            assertThrows(SecurityException.class, () -> grants.approve(stale,
                    List.of(READ.name, McpResourceScope.key(FIRST.id)), app));
            assertFalse(grants.read(service, caller).permits(READ));
            assertThrows(SecurityException.class, () -> current(stale));
        } finally { owner.destroy(); }
    }

    @Test public void transientResourceFailureDoesNotWithdrawPendingOfferOrExistingSelection() throws Exception {
        available = List.of(FIRST, SECOND);
        ServiceController<Accounts> owner = Robolectric.buildService(Accounts.class).create();
        String service = new ComponentName(app, Accounts.class).flattenToString();
        try {
            Grants.Pending approved = grants.issue(service, McpConsentActivity.class.getName(),
                    caller,List.of(READ,WRITE),available);
            grants.approve(approved,List.of(READ.name,McpResourceScope.key(FIRST.id)),app);
            Grants.Pending pending = grants.issue(service, McpConsentActivity.class.getName(),
                    caller,List.of(READ,WRITE),available);
            available = null;
            assertThrows(IllegalStateException.class, () -> current(pending));
            assertEquals(approved.revision, grants.read(service, caller).approved);
            available = List.of(FIRST,SECOND);
            assertSameOffer(pending,current(pending));
            assertTrue(grants.read(service, caller).permits(READ));
        } finally {
            available = List.of(FIRST,SECOND);
            owner.destroy();
        }
    }

    private static void awaitMain(BooleanSupplier ready) throws Exception {
        long start = System.nanoTime();
        while (!ready.getAsBoolean() && System.nanoTime()-start < TimeUnit.SECONDS.toNanos(5)) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertTrue("Timed out waiting for resource consent", ready.getAsBoolean());
    }

    private static Reply execute(IAndroidMcpProvider binder, String tool, String account) throws Exception {
        Reply reply = new Reply();
        binder.rpc(request("tools/call", params().put("name", tool)
                .put("arguments",new JSONObject().put("account",account))), reply);
        reply.await();
        return reply;
    }
}
