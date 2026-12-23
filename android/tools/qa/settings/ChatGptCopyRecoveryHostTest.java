package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import kotlin.ResultKt;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadows.ShadowChoreographer;
import smallthingz.ui.components.NativeColorScheme;
import smallthingz.ui.components.NativeFeedbackTone;
import smallthingz.ui.components.NativeGroupLayout;
import smallthingz.ui.components.NativeLabeledTextField;
import smallthingz.ui.platform.AndroidUiDispatcher;
import smallthingz.ui.reverb.ReverbAppFeedbackHostView;
import smallthingz.ui.reverb.ReverbDesign;
import smallthingz.ui.runtime.MonotonicFrameClock;
import smallthingz.ui.text.view.ParagraphView;

/** SOURCE PREPARATION ONLY: one new actual-Activity HOST_COMPONENT recovery case.
 * Reuses ActualPhoneActivityIsolation, PhoneActivityPublicUi, and the historical
 * framework MemoryClipboard boundary. No private product invocation/state writes,
 * Apply, fake window focus, live credentials, service launch, or network actions.
 *
 * Runtime admission: root serial window + both locks; Turing must inventory the
 * actual loaded app/shared/resource/adapter tuple and reuse the existing native
 * assets. The revision properties below are dispatch assertions, NOT binding proof.
 * Do not use the historical 139ad/a7a verifier or relabel retained 104 resources as
 * current. The unchanged isolation adapter's verifier remains Turing's dependency.
 * No receipt writer: stdout/stderr and native PNGs only. Run from the source
 * checkout; control.copyRecovery.output must name an existing coordinator-owned
 * external directory. Root must inspect the visible error/success PNGs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class,
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class,
        ChatGptCopyRecoveryHostTest.MemoryClipboard.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ChatGptCopyRecoveryHostTest {
    private static final String METHOD="copyFailureThenPublicRetryPreservesDraftAndClipboard";
    private static final String COMPONENT_IDENTITY="HOST_COMPONENT:9155-all-app-classes+104-retained-resources+shared0ab";
    private static final String SHARED="0ab46c855a4447a9e874523f0a7d8320b64642d6";
    private static final PhoneTunnelCredentialField[] FIELDS={
        PhoneTunnelCredentialField.CHATGPT_ID, PhoneTunnelCredentialField.CHATGPT_KEY};
    private static final String[] VALUES={"synthetic-copy-recovery-id", "synthetic-copy-recovery-key-42"};

    /** Only a framework clipboard boundary; counters distinguish attempts from writes. */
    @Implements(ClipboardManager.class)
    public static class MemoryClipboard {
        static ClipData primary;
        static int attempts, writes, failures, clears;
        static boolean throwOnWrite;
        @Resetter public static void reset() {
            primary=null; attempts=0; writes=0; failures=0; clears=0; throwOnWrite=false;
        }
        @Implementation protected void setPrimaryClip(ClipData clip) {
            attempts++;
            if (throwOnWrite) { failures++; throw new SecurityException("synthetic clipboard failure"); }
            primary=clip; writes++;
        }
        @Implementation protected ClipData getPrimaryClip() { return primary; }
        @Implementation protected boolean hasPrimaryClip() { return primary!=null; }
        @Implementation protected android.content.ClipDescription getPrimaryClipDescription() {
            return primary==null?null:primary.getDescription();
        }
        @Implementation protected void clearPrimaryClip() { clears++; primary=null; }
    }

    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private ClipboardManager clipboard;
    private Path captureOutput;
    private final EditText[] retainedEditors=new EditText[2];

    public static void main(String[] args) {
        if(args.length!=0)throw new IllegalArgumentException("Only the new copy recovery case is dispatched");
        org.junit.runner.JUnitCore core=new org.junit.runner.JUnitCore();
        final int[] assumptions={0};
        core.addListener(new org.junit.runner.notification.RunListener(){
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure){assumptions[0]++;}
        });
        org.junit.runner.Result result=core.run(org.junit.runner.Request.method(ChatGptCopyRecoveryHostTest.class,METHOD));
        for(org.junit.runner.notification.Failure failure:result.getFailures())System.err.println(failure.getTrace());
        System.out.println("COPY_RECOVERY HOST_COMPONENT run="+result.getRunCount()+" failures="+result.getFailureCount()
            +" ignored="+result.getIgnoreCount()+" assumptions="+assumptions[0]);
        System.exit(result.wasSuccessful()&&result.getRunCount()==1&&result.getIgnoreCount()==0&&assumptions[0]==0?0:1);
    }

    @Before public void prepare() throws Exception {
        assertEquals("Root serial-window admission required","true",System.getProperty("control.copyRecovery.rootAdmitted"));
        assertEquals("Exact inventoried host component binding required",COMPONENT_IDENTITY,System.getProperty("control.actualActivity.expectedAppRevision"));
        assertEquals("Current shared binding required",SHARED,System.getProperty("control.copyRecovery.expectedSharedRevision"));
        String output=System.getProperty("control.copyRecovery.output");
        assertNotNull("Explicit root-owned PNG output directory required",output);
        captureOutput=Path.of(output);
        assertTrue("Absolute PNG output path required",captureOutput.isAbsolute());
        captureOutput=captureOutput.normalize();
        assertTrue("Root must create the output directory",Files.isDirectory(captureOutput));
        assertEquals("No symlink output or ancestors",captureOutput,captureOutput.toRealPath());
        assertEquals("Output owned by the dispatching user",System.getProperty("user.name"),Files.getOwner(captureOutput).getName());
        Path checkout=Path.of("").toRealPath();
        assertTrue("Dispatch from the source checkout",Files.isRegularFile(checkout.resolve("tools/qa/settings/ChatGptCopyRecoveryHostTest.java")));
        assertFalse("PNG output stays outside the checkout",captureOutput.startsWith(checkout));
        MemoryClipboard.reset();
        root=new ActualPhoneActivityIsolation();
        activity=root.openCommittedLightSettings();
        assertEquals(PhoneActivity.class,activity.getClass());
        assertTrue("Ordinary Settings entry must qualify; no focus fallback",PhoneActivityPublicUi.isSettings(activity));
        click(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_tunnel_chatgpt));
        clipboard=activity.getSystemService(ClipboardManager.class);assertNotNull(clipboard);
        assertNull(clipboard.getPrimaryClip());
        for(PhoneTunnelCredentialField field:FIELDS) {
            EditText editor=editor(field);
            assertEquals("Fresh synthetic field",0,editor.length());
            assertTrue(editor.getTransformationMethod() instanceof PasswordTransformationMethod);
        }
        assertEquals(0,MemoryClipboard.attempts);assertNoFeedback();root.verifyIsolation();
    }

    @After public void close() throws Exception {
        try {
            MemoryClipboard.throwOnWrite=false;
            if(clipboard!=null)clipboard.clearPrimaryClip();
        } finally {
            try { if(root!=null)try{root.verifyIsolation();}finally{root.close();} }
            finally { MemoryClipboard.reset(); }
        }
    }

    @Test public void copyFailureThenPublicRetryPreservesDraftAndClipboard() throws Exception {
        for(int i=0;i<FIELDS.length;i++) {
            EditText editor=editor(FIELDS[i]);
            show(editor);assertTrue(editor.isEnabled());assertNotNull(editor.getKeyListener());
            assertTrue(editor.requestFocus());settle();
            Bundle args=new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,VALUES[i]);
            assertTrue("Real public editor action",editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args));
            settle();retainedEditors[i]=editor(FIELDS[i]);
        }
        assertDrafts();
        clipboard.setPrimaryClip(ClipData.newPlainText("fixture sentinel","synthetic previous clipboard"));
        for(int i=0;i<FIELDS.length;i++) {
            PhoneTunnelCredentialField field=FIELDS[i];
            ClipData before=clipboard.getPrimaryClip();
            int attempts=MemoryClipboard.attempts,writes=MemoryClipboard.writes,failures=MemoryClipboard.failures;
            click(action(field,activity.getString(dev.aicore.app.R.string.rc_tunnel_show_field,activity.getString(field.getLabel()))));
            assertNull(editor(field).getTransformationMethod());
            assertEquals("Reveal never copies",attempts,MemoryClipboard.attempts);
            View copy=action(field,activity.getString(dev.aicore.app.R.string.rc_connection_copy));
            MemoryClipboard.throwOnWrite=true;
            try { click(copy); } finally { MemoryClipboard.throwOnWrite=false; }
            assertEquals("Failure boundary actually reached once",attempts+1,MemoryClipboard.attempts);
            assertEquals(failures+1,MemoryClipboard.failures);
            assertEquals("Failed clipboard attempt performs no write",writes,MemoryClipboard.writes);
            assertSame("Failed Copy preserves previous clipboard",before,clipboard.getPrimaryClip());
            assertDrafts();assertFeedbackExpires(field,false);
            assertSame("No delayed overwrite or clearing",before,clipboard.getPrimaryClip());
            assertEquals("No automatic retry",attempts+1,MemoryClipboard.attempts);
            assertEquals(0,MemoryClipboard.clears);
            assertSame("Retry uses the retained public control",copy,action(field,activity.getString(dev.aicore.app.R.string.rc_connection_copy)));

            click(copy); // Explicit user retry: no edit, re-reveal, or private recovery call.
            assertEquals(attempts+2,MemoryClipboard.attempts);
            assertEquals(writes+1,MemoryClipboard.writes);
            assertEquals(failures+1,MemoryClipboard.failures);
            ClipData copied=clipboard.getPrimaryClip();assertNotNull(copied);
            assertEquals(1,copied.getItemCount());assertTrue(copied.getDescription().hasMimeType("text/plain"));
            assertTrue(activity.getString(field.getLabel()).contentEquals(copied.getDescription().getLabel()));
            assertTrue("Exact selected field, not mask or sibling",VALUES[i].contentEquals(copied.getItemAt(0).getText()));
            assertNotNull(copied.getDescription().getExtras());
            assertTrue(copied.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE",false));
            assertDrafts();assertFeedbackExpires(field,true);
            assertSame("Feedback expiry preserves successful copy",copied,clipboard.getPrimaryClip());
            assertEquals("No delayed retry",attempts+2,MemoryClipboard.attempts);
            assertEquals(0,MemoryClipboard.clears);
            System.out.println("COPY_RECOVERY field="+field.name()+" failure=1 retrySuccess=1 draftPreserved=true clipboardPreserved=true");
        }
        assertEquals("Both fields reached the framework failure boundary",2,MemoryClipboard.failures);
        assertEquals("One sentinel plus two explicit retries",3,MemoryClipboard.writes);
        assertEquals("No hidden clipboard attempts",5,MemoryClipboard.attempts);
        assertDrafts();root.verifyIsolation();
    }

    private void settle() throws Exception { root.settleLayout(activity); }
    private void show(View view) throws Exception {
        assertTrue(view.isAttachedToWindow());assertTrue(view.isShown());
        Rect local=new Rect();view.getDrawingRect(local);
        view.requestRectangleOnScreen(local,true);settle();
        Rect visible=new Rect();
        assertTrue("Actual visible public control",view.getGlobalVisibleRect(visible)&&!visible.isEmpty());
    }
    private void click(View view) throws Exception {
        show(view);assertTrue(view.isEnabled());assertTrue(view.hasWindowFocus());
        AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();assertNotNull(node);
        try { assertTrue("Public action enabled",node.isEnabled()); } finally { node.recycle(); }
        assertTrue("Production bound click",view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));settle();
    }
    private NativeLabeledTextField field(PhoneTunnelCredentialField id) {
        String label=activity.getString(id.getLabel());NativeLabeledTextField found=null;
        for(View view:PhoneActivityPublicUi.views(PhoneActivityPublicUi.decor(activity))) {
            if(!(view instanceof NativeLabeledTextField)||!view.isShown())continue;
            NativeLabeledTextField candidate=(NativeLabeledTextField)view;
            AccessibilityNodeInfo node=candidate.getEditor().createAccessibilityNodeInfo();
            if(node==null)continue;
            try { if(label.contentEquals(node.getHintText()==null?"":node.getHintText())) {
                assertNull("Unique public credential field",found);found=candidate;
            } } finally { node.recycle(); }
        }
        assertNotNull("Public labeled credential editor",found);return found;
    }
    private EditText editor(PhoneTunnelCredentialField id) { return field(id).getEditor(); }
    private View action(PhoneTunnelCredentialField id,String label) {
        View found=null;
        for(View view:PhoneActivityPublicUi.views(field(id).getTrailingHost())) {
            if(!view.isShown())continue;
            AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();if(node==null)continue;
            try {
                boolean named=label.contentEquals(node.getContentDescription()==null?"":node.getContentDescription())
                    ||label.contentEquals(node.getText()==null?"":node.getText());
                if(named&&(node.isClickable()||node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))) {
                    assertNull("Unique public field action",found);found=view;
                }
            } finally { node.recycle(); }
        }
        assertNotNull("Public field action",found);return found;
    }
    private void assertDrafts() {
        for(int i=0;i<FIELDS.length;i++) {
            assertSame("Same retained editor",retainedEditors[i],editor(FIELDS[i]));
            assertEquals("Draft unchanged",VALUES[i],editor(FIELDS[i]).getText().toString());
        }
    }
    private List<ReverbAppFeedbackHostView> feedback() {
        List<ReverbAppFeedbackHostView> found=new ArrayList<>();
        for(View view:PhoneActivityPublicUi.views(PhoneActivityPublicUi.decor(activity)))
            if(view instanceof ReverbAppFeedbackHostView&&view.isAttachedToWindow()&&view.isShown())found.add((ReverbAppFeedbackHostView)view);
        return found;
    }
    private void assertNoFeedback() { assertTrue("No retained transient outcome",feedback().isEmpty()); }
    private void assertFeedbackExpires(PhoneTunnelCredentialField field,boolean success) throws Exception {
        List<ReverbAppFeedbackHostView> found=feedback();assertEquals("One actual feedback view",1,found.size());
        ReverbAppFeedbackHostView host=found.get(0);
        String wanted=activity.getString(success?dev.aicore.app.R.string.rc_token_copied:dev.aicore.app.R.string.rc_copy_failed);
        String unwanted=activity.getString(success?dev.aicore.app.R.string.rc_copy_failed:dev.aicore.app.R.string.rc_token_copied);
        NativeGroupLayout surface=null;int labels=0;
        for(View view:PhoneActivityPublicUi.views(host)) {
            if(view instanceof ParagraphView) {
                String text=((ParagraphView)view).getText();
                if(wanted.equals(text))labels++;
                assertNotEquals("No opposite outcome",unwanted,text);
                for(String value:VALUES)assertFalse("Outcome contains no credential text",text.contains(value));
            }
            if(view instanceof NativeGroupLayout) { assertNull(surface);surface=(NativeGroupLayout)view; }
        }
        assertEquals("Exact localized outcome",1,labels);assertNotNull(surface);
        NativeColorScheme palette=ReverbDesign.INSTANCE.getAppearance().resolveColorScheme(activity,false);
        assertEquals("Actual error/success tone",success?palette.getPrimaryContainer():palette.getErrorContainer(),surface.getPaintedFillColor());
        // Read the real production duration contract; never duplicate its tone/text clamp.
        // This standalone value object is not injected into the Activity or its controller.
        long base=new PhoneFeedbackQueue.Event(wanted.trim(),success?NativeFeedbackTone.SUCCESS:NativeFeedbackTone.ERROR)
            .getBaseTimeoutMillis();
        AccessibilityManager manager=activity.getSystemService(AccessibilityManager.class);
        long timeout=Build.VERSION.SDK_INT>=29&&manager!=null
            ?Math.max(base,(long)manager.getRecommendedTimeoutMillis((int)base,AccessibilityManager.FLAG_CONTENT_TEXT)):base;
        boolean paused=ShadowChoreographer.isPaused();
        try {
            ShadowChoreographer.setPaused(true);
            long visibleDeadline=System.nanoTime()+2_000_000_000L;
            while((host.getWidth()==0||host.getHeight()==0)&&System.nanoTime()<visibleDeadline)pump();
            Rect visible=new Rect();
            assertTrue(host.hasWindowFocus()&&host.getGlobalVisibleRect(visible)&&!visible.isEmpty());
            long first=awaitMainFrame(visibleDeadline),second=awaitMainFrame(visibleDeadline);
            assertTrue("Two actual Main frames",second>first);
            assertTrue("Feedback remains visible after frame barrier",host.isAttachedToWindow()&&host.isShown());
            long deadline=System.nanoTime()+(timeout+1500L)*1_000_000L;
            snapshotVisibleFeedback(host,field,success);
            while(!feedback().isEmpty()&&System.nanoTime()<deadline)pump();
            settle();assertNoFeedback();
        } finally { ShadowChoreographer.setPaused(paused); }
    }
    private void snapshotVisibleFeedback(ReverbAppFeedbackHostView host,PhoneTunnelCredentialField field,boolean success) throws Exception {
        assertDrafts();
        Rect visible=new Rect();
        assertTrue("Capture actual feedback before expiry",host.isAttachedToWindow()&&host.isShown()
            &&host.hasWindowFocus()&&host.getGlobalVisibleRect(visible)&&!visible.isEmpty());
        View decor=activity.getWindow().getDecorView();
        assertTrue(decor.getWidth()>0&&decor.getHeight()>0);
        Path file=captureOutput.resolve(field.name()+"-"+(success?"success":"error")+".png");
        Bitmap bitmap=Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);
        try {
            decor.draw(new Canvas(bitmap));
            assertTrue("Feedback still visible in the captured frame",host.isAttachedToWindow()&&host.isShown()
                &&host.getGlobalVisibleRect(visible)&&!visible.isEmpty());
            try(OutputStream out=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
                assertTrue("Native PNG encoded",bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
            }
        } finally { bitmap.recycle(); }
        System.out.println("COPY_RECOVERY PNG="+file+" outcome="+(success?"success":"error")+" requiresRootVisualInspection=true");
    }
    private void pump() throws Exception {
        Thread.sleep(16);root.advanceUiTime(activity,16);
        assertTrue("No forced focus during observation",activity.hasWindowFocus());
    }
    private long awaitMainFrame(long deadline) throws Exception {
        CoroutineContext context=AndroidUiDispatcher.Companion.getMain();
        MonotonicFrameClock clock=context.get(MonotonicFrameClock.Key);assertNotNull(clock);
        final class Probe implements Continuation<Long> {
            boolean completed;long nanos;
            @Override public CoroutineContext getContext(){return context;}
            @Override public void resumeWith(Object result){ResultKt.throwOnFailure(result);nanos=((Long)result).longValue();completed=true;}
        }
        Probe probe=new Probe();Object result=clock.withFrameNanos(nanos->nanos,probe);
        if(result!=IntrinsicsKt.getCOROUTINE_SUSPENDED())probe.resumeWith(result);
        while(!probe.completed&&System.nanoTime()<deadline)pump();
        assertTrue("Actual frame delivered within bounded admission",probe.completed);return probe.nanos;
    }
}
