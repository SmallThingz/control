package app.smallthingz.mcp.provider;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;

public class ProviderWorkerRecreationTest extends ProviderTestFixture {
    public static class RecordingService extends McpProviderService {
        Callable<String> record;
        final McpTool tool = McpTool.action("record", "Record one effect", "1", McpInputs.none(),
                (call, args) -> McpTool.text(record.call()));
        @Override protected Collection<McpTool> registeredTools() { return List.of(tool); }
    }

    private static IAndroidMcpProvider bind(RecordingService service) {
        return IAndroidMcpProvider.Stub.asInterface(service.onBind(new Intent(McpProviderService.ACTION)));
    }

    private static Reply submit(IAndroidMcpProvider node, String request, List<Reply> submitted) throws Exception {
        Reply reply = new Reply();
        node.rpc(request, reply);
        submitted.add(reply);
        return reply;
    }

    private static void assertUnavailable(Reply reply) throws Exception {
        reply.await();
        assertEquals(3, reply.status);
        assertNull(reply.message);
        assertNull(reply.consent);
    }

    private static void assertRecorded(Reply reply, String expected) throws Exception {
        reply.await();
        assertEquals(0, reply.status);
        assertEquals(expected, new JSONObject(reply.message).getJSONObject("result")
                .getJSONArray("content").getJSONObject(0).getString("text"));
    }

    @Test public void recreationKeepsOldAndNewEffectsOnOneBoundedSerialQueue() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> effects = Collections.synchronizedList(new ArrayList<>());
        List<Reply> submitted = new ArrayList<>();
        List<Reply> queuedReads = new ArrayList<>();
        String record = request("tools/call", params().put("name", "record").put("arguments", new JSONObject()));
        String list = request("tools/list", params());
        int previousUid = Binder.getCallingUid();
        ServiceController<RecordingService> old = Robolectric.buildService(RecordingService.class).create();
        ServiceController<RecordingService> replacement = null;
        try {
            old.get().record = () -> {
                effects.add("old entered");
                entered.countDown();
                release.await();
                effects.add("old finished");
                return "old";
            };
            String component = new ComponentName(app, RecordingService.class).flattenToString();
            approve(component, caller, old.get().tool);
            IAndroidMcpProvider oldNode = bind(old.get());
            ShadowBinder.setCallingUid(caller.uid);
            Reply first = submit(oldNode, record, submitted);
            assertTrue("Old handler entered", entered.await(5, TimeUnit.SECONDS));

            // Leave one slot for the replacement. The next overflow reply observes the shared
            // queue synchronously through Binder while the original handler is still pinned.
            for (int i = 0; i < 15; i++) queuedReads.add(submit(oldNode, list, submitted));
            old.destroy();
            old = null;
            replacement = Robolectric.buildService(RecordingService.class).create();
            replacement.get().record = () -> {
                effects.add("new entered");
                return "new";
            };
            IAndroidMcpProvider newNode = bind(replacement.get());
            assertUnavailable(submit(oldNode, record, submitted));
            Reply second = submit(newNode, record, submitted);
            assertUnavailable(submit(newNode, list, submitted));
            assertEquals(List.of("old entered"), effects);

            release.countDown();
            assertRecorded(first, "old");
            for (Reply reply : queuedReads) {
                reply.await();
                assertEquals(0, reply.status);
                assertEquals("record", new JSONObject(reply.message).getJSONObject("result")
                        .getJSONArray("tools").getJSONObject(0).getString("name"));
            }
            assertRecorded(second, "new");
            assertEquals(List.of("old entered", "old finished", "new entered"), effects);
        } finally {
            release.countDown();
            try {
                for (Reply reply : submitted) reply.await();
            } finally {
                ShadowBinder.setCallingUid(previousUid);
                if (old != null) old.destroy();
                if (replacement != null) replacement.destroy();
            }
        }
    }
}
