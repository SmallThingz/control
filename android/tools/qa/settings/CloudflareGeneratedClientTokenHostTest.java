package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Application;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.Choreographer;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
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
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSystem;
import smallthingz.ui.animation.view.ViewColorTransition;
import smallthingz.ui.components.NativeSelectionIndicator;
import smallthingz.ui.components.NativeColorScheme;
import smallthingz.ui.components.NativeFeedbackTone;
import smallthingz.ui.components.NativeGroupLayout;
import smallthingz.ui.components.NativeLabeledTextField;
import smallthingz.ui.platform.AndroidUiDispatcher;
import smallthingz.ui.reverb.ReverbAppFeedbackHostView;
import smallthingz.ui.reverb.ReverbDesign;
import smallthingz.ui.runtime.MonotonicFrameClock;
import smallthingz.ui.text.view.ParagraphView;

import dev.aicore.app.phone.ChatGptCopyRecoveryHostTest.MemoryClipboard;

/** One uncovered actual-Settings generated-client-token HOST_COMPONENT case.
 * Uses the existing Activity isolation/public-UI adapters and MemoryClipboard only.
 * No Apply, service/provider/network action, private product mutation, fake focus,
 * or ChatGPT test dispatch. All data belongs to a fresh synthetic sandbox.
 *
 * SOURCE FREEZE FIRST: Mill/Hegel review, then root serial admission with both locks.
 * Turing's binding fork must verify the exact current 8274 source/full app classes,
 * fixture/helper class origins, shared 0ab, and unchanged strict historical 104
 * resource proof. The identity property below is an assertion, not provenance.
 * Reuse existing native assets. No JSON writer. Only stdout/stderr and native PNGs
 * in an explicitly supplied, existing coordinator-owned external directory.
 * Root must visually inspect the masked field frame and error/success feedback-only
 * subtree captures before acceptance. Feedback captures do not qualify whole UI.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class,
    instrumentedPackages={"smallthingz.ui.animation.view.ViewColorTransition","smallthingz.ui.components.NativeSelectionIndicator"},
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class,
        MemoryClipboard.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CloudflareGeneratedClientTokenHostTest {
    private static final String METHOD="generatedClientTokenCopyRecoveryAndUndo";
    private static final String COMPONENT_IDENTITY="HOST_COMPONENT:8274-all-app-classes+104-retained-resources+shared0ab";
    private static final String SHARED="0ab46c855a4447a9e874523f0a7d8320b64642d6";
    private static final PhoneTunnelCredentialField TOKEN=PhoneTunnelCredentialField.CLIENT_TOKEN;
    private static final PhoneTunnelCredentialField ORIGIN=PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN;
    private static final PhoneTunnelCredentialField MCP=PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL;
    private static final String DRAFT_ORIGIN="https://draft.example.invalid";
    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private ClipboardManager clipboard;
    private Path captureOutput;
    private EditText retainedOrigin,retainedToken;
    private String generatedToken;

    public static void main(String[] args) {
        boolean probe=args.length==1&&"--frame-probe".equals(args[0]);
        if(args.length!=0&&!probe)throw new IllegalArgumentException("Only the named Cloudflare case or isolated frame probe is dispatched");
        org.junit.runner.JUnitCore core=new org.junit.runner.JUnitCore();
        final int[] assumptions={0};
        core.addListener(new org.junit.runner.notification.RunListener(){
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure){assumptions[0]++;}
        });
        org.junit.runner.Result result=core.run(org.junit.runner.Request.method(
            probe?FrameClockProbe.class:CloudflareGeneratedClientTokenHostTest.class,
            probe?"pausedFramesSettleRealSharedAnimations":METHOD));
        for(org.junit.runner.notification.Failure failure:result.getFailures())System.err.println(failure.getTrace());
        System.out.println((probe?"SHARED_FRAME_CLOCK_PROBE":"CLOUDFLARE_GENERATED_TOKEN HOST_COMPONENT")+" run="+result.getRunCount()+" failures="+result.getFailureCount()
            +" ignored="+result.getIgnoreCount()+" assumptions="+assumptions[0]);
        System.exit(result.wasSuccessful()&&result.getRunCount()==1&&result.getIgnoreCount()==0&&assumptions[0]==0?0:1);
    }

    @Before public void prepare() throws Exception {
        // Preserve the historical adapter unchanged; disable its optional JSON diagnostics.
        assertNull("No historical JSON diagnostic writer",System.getProperty("control.theme03.output"));
        assertEquals("Root serial-window admission required","true",System.getProperty("control.cloudflareGeneratedToken.rootAdmitted"));
        assertEquals("Exact inventoried host component binding required",COMPONENT_IDENTITY,System.getProperty("control.actualActivity.expectedAppRevision"));
        assertEquals("Current shared binding required",SHARED,System.getProperty("control.cloudflareGeneratedToken.expectedSharedRevision"));
        String output=System.getProperty("control.cloudflareGeneratedToken.output");
        assertNotNull("Explicit root-owned PNG output directory required",output);
        captureOutput=Path.of(output);
        assertTrue("Absolute PNG output path required",captureOutput.isAbsolute());
        captureOutput=captureOutput.normalize();
        assertTrue("Root must create the output directory",Files.isDirectory(captureOutput));
        assertEquals("No symlink output or ancestors",captureOutput,captureOutput.toRealPath());
        assertEquals("Output owned by the dispatching user",System.getProperty("user.name"),Files.getOwner(captureOutput).getName());
        Path checkout=Path.of("").toRealPath();
        assertTrue("Dispatch from the source checkout",Files.isRegularFile(checkout.resolve("tools/qa/settings/CloudflareGeneratedClientTokenHostTest.java")));
        assertFalse("PNG output stays outside the checkout",captureOutput.startsWith(checkout));
        MemoryClipboard.reset();
        root=new ActualPhoneActivityIsolation();
        activity=root.openCommittedLightSettings();
        assertEquals(PhoneActivity.class,activity.getClass());
        assertTrue("Ordinary Settings entry must qualify; no focus fallback",PhoneActivityPublicUi.isSettings(activity));
        click(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_tunnel_cloudflare));
        assertCloudflareSelected();
        clipboard=activity.getSystemService(ClipboardManager.class);assertNotNull(clipboard);
        assertNull(clipboard.getPrimaryClip());
        assertEmptyConfiguration();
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

    @Test public void generatedClientTokenCopyRecoveryAndUndo() throws Exception {
        retainedOrigin=editor(ORIGIN);retainedToken=editor(TOKEN);
        show(retainedOrigin);assertTrue(retainedOrigin.isEnabled());assertNotNull(retainedOrigin.getKeyListener());
        assertTrue(retainedOrigin.requestFocus());settle();
        Bundle args=new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,DRAFT_ORIGIN);
        assertTrue("Real public origin edit",retainedOrigin.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args));
        settle();
        assertEquals(DRAFT_ORIGIN,editor(ORIGIN).getText().toString());
        assertSavedMcpEmpty();
        clipboard.setPrimaryClip(ClipData.newPlainText("fixture sentinel","synthetic previous clipboard"));
        ClipData sentinel=clipboard.getPrimaryClip();
        click(action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_client_token_generate)));
        assertSame("Generate retains the read-only field",retainedToken,editor(TOKEN));
        assertReadOnly(TOKEN);assertMaskedToken();
        assertTrue("Generate stages a displayed mask",editor(TOKEN).length()>0);
        assertNull("Masked token has no Copy action",findAction(TOKEN,activity.getString(dev.aicore.app.R.string.rc_token_copy)));
        assertTrue(action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_client_token_show)).isEnabled());
        assertTrue(action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_client_token_regenerate)).isEnabled());
        assertTrue("Generate preserves prior clipboard",sentinel==clipboard.getPrimaryClip());assertEquals("Generate does not copy",1,MemoryClipboard.attempts);
        assertEquals(DRAFT_ORIGIN,editor(ORIGIN).getText().toString());assertSavedMcpEmpty();
        show(field(TOKEN));
        awaitProviderSelectionFrames();
        assertCloudflareSelected();assertMaskedToken();
        snapshotVisibleView(field(TOKEN),"CLIENT_TOKEN-masked.png");

        click(action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_client_token_show)));
        assertNull(editor(TOKEN).getTransformationMethod());assertReadOnly(TOKEN);
        // Read only the actual freshly generated sandbox value after public Reveal.
        // Never seed, replace, or print the product's generated-token state.
        generatedToken=editor(TOKEN).getText().toString();assertFalse(generatedToken.isEmpty());
        assertFalse("Reveal replaces the mask",generatedToken.contains("•"));
        assertEquals("Reveal does not copy",1,MemoryClipboard.attempts);
        assertDrafts();
        View copy=action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_token_copy));
        MemoryClipboard.throwOnWrite=true;
        try { click(copy); } finally { MemoryClipboard.throwOnWrite=false; }
        assertEquals("Failure reaches the real clipboard boundary once",2,MemoryClipboard.attempts);
        assertEquals(1,MemoryClipboard.failures);assertEquals("Only sentinel written",1,MemoryClipboard.writes);
        assertTrue("Failure preserves prior clipboard",sentinel==clipboard.getPrimaryClip());
        assertDrafts();assertFeedbackExpires(TOKEN,false);
        assertTrue("No delayed overwrite or clearing",sentinel==clipboard.getPrimaryClip());
        assertEquals("No automatic retry",2,MemoryClipboard.attempts);assertEquals(0,MemoryClipboard.clears);
        assertSame("Retained public Copy admits retry",copy,action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_token_copy)));

        click(copy);
        assertEquals(3,MemoryClipboard.attempts);assertEquals(2,MemoryClipboard.writes);assertEquals(1,MemoryClipboard.failures);
        ClipData copied=clipboard.getPrimaryClip();assertNotNull(copied);
        assertEquals(1,copied.getItemCount());assertTrue(copied.getDescription().hasMimeType("text/plain"));
        assertTrue(activity.getString(dev.aicore.app.R.string.rc_token_clipboard_label).contentEquals(copied.getDescription().getLabel()));
        assertTrue("Exact generated token, not mask or origin",generatedToken.contentEquals(copied.getItemAt(0).getText()));
        assertNotNull(copied.getDescription().getExtras());
        assertTrue(copied.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE",false));
        assertDrafts();assertFeedbackExpires(TOKEN,true);
        assertTrue("Feedback expiry preserves successful copy",copied==clipboard.getPrimaryClip());
        assertDrafts();

        click(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_settings_undo));
        // Undo also restores the saved provider. Leave through the actual header and
        // reenter Settings normally; no Activity recreation or staged-state setter.
        click(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_back_to_control));
        assertFalse("Returned from Settings",PhoneActivityPublicUi.isSettings(activity));
        View settings=PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_settings_title);
        show(settings);assertTrue(settings.hasWindowFocus());assertTrue(settings.requestFocus());
        PhoneActivityPublicUi.press(activity,android.view.KeyEvent.KEYCODE_DPAD_CENTER,0);settle();
        assertTrue("Ordinary Settings reopen; no focus fallback",PhoneActivityPublicUi.isSettings(activity));
        click(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_tunnel_cloudflare));
        assertEmptyConfiguration();
        assertTrue("Undo/reopen does not alter clipboard",copied==clipboard.getPrimaryClip());
        assertEquals("No hidden copy attempts",3,MemoryClipboard.attempts);
        assertEquals(2,MemoryClipboard.writes);assertEquals(1,MemoryClipboard.failures);assertEquals(0,MemoryClipboard.clears);
        assertNoFeedback();root.verifyIsolation();
        System.out.println("CLOUDFLARE_GENERATED_TOKEN generate=1 readOnly=true masked=true unappliedMcpEmpty=true failure=1 publicRetry=1 undoReopenEmpty=true");
    }

    private void assertCloudflareSelected() {
        int[] labels={dev.aicore.app.R.string.rc_tunnel_cloudflare,dev.aicore.app.R.string.rc_tunnel_chatgpt};
        for(int index=0;index<labels.length;index++) {
            View choice=PhoneActivityPublicUi.action(activity,labels[index]);
            AccessibilityNodeInfo node=choice.createAccessibilityNodeInfo();assertNotNull(node);
            try {
                assertTrue("Provider exposes checkable public semantics",node.isCheckable());
                assertEquals("Cloudflare checked and ChatGPT unchecked",index==0,node.isChecked());
            } finally { node.recycle(); }
        }
    }
    private void awaitProviderSelectionFrames() throws Exception {
        boolean paused=ShadowChoreographer.isPaused();
        try {
            // Keep VSYNC scheduled, not synchronously self-draining. The two shared
            // clock callers use the supported instrumentation configuration above.
            // Wall admission and virtual animation time are deliberately separate.
            ShadowChoreographer.setPaused(true);
            assertEquals(Duration.ofMillis(16),ShadowChoreographer.getFrameDelay());
            long started=ShadowSystem.nanoTime(),deadline=System.nanoTime()+2_000_000_000L;
            long first=awaitMainFrame(deadline),last=first;
            assertTrue("Framework frames use the shared virtual animation timebase",first>=started);
            while(last-first<160_000_000L&&System.nanoTime()<deadline) {
                long next=awaitMainFrame(deadline);
                assertTrue("Provider animation frames progress",next>last);last=next;
            }
            assertTrue("Actual provider frames span at least 160ms",last-first>=160_000_000L);
            settle();assertCloudflareSelected();
        } finally { ShadowChoreographer.setPaused(paused); }
    }

    /** Scheduler admission only: no PhoneActivity, provider, clipboard, or token flow. */
    @RunWith(RobolectricTestRunner.class)
    @Config(sdk=36, application=Application.class,
        instrumentedPackages={"smallthingz.ui.animation.view.ViewColorTransition","smallthingz.ui.components.NativeSelectionIndicator"})
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @LooperMode(LooperMode.Mode.PAUSED)
    public static class FrameClockProbe {
        @Test public void pausedFramesSettleRealSharedAnimations() throws Exception {
            VerifyHome15Freeze.verify();
            Class<?> marker=Class.forName("org.robolectric.internal.bytecode.ShadowedObject");
            assertTrue("Actual color clock caller instrumented",marker.isAssignableFrom(ViewColorTransition.class));
            assertTrue("Actual selector clock caller instrumented",marker.isAssignableFrom(NativeSelectionIndicator.class));
            boolean paused=ShadowChoreographer.isPaused();
            Duration delay=ShadowChoreographer.getFrameDelay();
            ActivityController<Activity> owner=null;
            ViewColorTransition colors=null;NativeSelectionIndicator indicator=null;
            try {
                ShadowChoreographer.setPaused(true);
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
                owner=Robolectric.buildActivity(Activity.class).setup().visible();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
                View decor=owner.get().getWindow().getDecorView();
                assertTrue("Framework traversal established attachment",decor.isAttachedToWindow());
                Object frameworkRoot=org.robolectric.util.ReflectionHelpers.callInstanceMethod(decor,"getViewRootImpl");
                assertNotNull("Attached framework owner has a real ViewRoot",frameworkRoot);
                // Same host visibility event as the retained Activity adapter; no
                // focus dispatch, AttachInfo mutation, or product visibility setter.
                org.robolectric.util.ReflectionHelpers.callInstanceMethod(frameworkRoot,"dispatchAppVisibility",
                    org.robolectric.util.ReflectionHelpers.ClassParameter.from(boolean.class,true));
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
                assertTrue("Framework owner remains attached",decor.isAttachedToWindow());
                assertEquals("Framework window visibility delivered",View.VISIBLE,decor.getWindowVisibility());
                assertTrue("Framework owner shown before animations",decor.isShown());
                colors=new ViewColorTransition(decor,new int[]{Color.RED},()->kotlin.Unit.INSTANCE,null);
                indicator=new NativeSelectionIndicator(decor,Color.GREEN);
                indicator.retarget(0,0,10,10);
                assertEquals(Color.GREEN,paintedPixel(indicator,5));
                long virtualStart=ShadowSystem.nanoTime();
                colors.retarget(Color.BLUE);indicator.retarget(10,0,20,10);
                assertEquals("Color does not snap",Color.RED,colors.color(0));
                assertEquals("Selector does not snap",Color.GREEN,paintedPixel(indicator,5));
                long first=-1,last=-1,wallDeadline=System.nanoTime()+2_000_000_000L;
                boolean intermediateColor=false;
                for(int step=0;step<12;step++) {
                    assertTrue("Independent process timeout also bounds blocked scheduler calls",System.nanoTime()<wallDeadline);
                    final long[] frame={-1};
                    Choreographer.getInstance().postFrameCallback(nanos->frame[0]=nanos);
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));
                    assertTrue("One bounded step delivers a virtual frame",frame[0]>=virtualStart);
                    if(first<0)first=frame[0];else assertTrue("Strictly progressing frames",frame[0]>last);
                    last=frame[0];int current=colors.color(0);
                    intermediateColor|=current!=Color.RED&&current!=Color.BLUE;
                }
                assertTrue("Delivered native frames span the full transition",last-first>=160_000_000L);
                assertTrue("Real color interpolation observed",intermediateColor);
                assertEquals("Real color animation settled",Color.BLUE,colors.color(0));
                assertFalse(colors.isInterpolating());
                assertEquals("Selector left its old bounds",Color.TRANSPARENT,paintedPixel(indicator,5));
                assertEquals("Selector reached new bounds",Color.GREEN,paintedPixel(indicator,15));
                System.out.println("SHARED_FRAME_CLOCK_PROBE instrumentedCallers=2 paused=true stepMillis=16 frames=12 realColorAndSelectorSettled=true");
            } finally {
                try {
                    if(indicator!=null)indicator.close();if(colors!=null)colors.close();
                    if(owner!=null)owner.pause().stop().destroy();
                } finally { ShadowChoreographer.setPaused(paused);ShadowChoreographer.setFrameDelay(delay); }
            }
        }
        private static int paintedPixel(NativeSelectionIndicator indicator,int x) {
            Bitmap bitmap=Bitmap.createBitmap(24,12,Bitmap.Config.ARGB_8888);
            try { indicator.draw(new Canvas(bitmap),0f);return bitmap.getPixel(x,5); }
            finally { bitmap.recycle(); }
        }
    }
    private void assertEmptyConfiguration() {
        assertEquals("No saved or staged origin",0,editor(ORIGIN).length());
        assertEquals("No saved or staged client token",0,editor(TOKEN).length());
        assertReadOnly(TOKEN);assertMaskedToken();assertSavedMcpEmpty();assertOtherCredentialsEmpty();
        assertFalse("Missing token cannot reveal",action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_client_token_show)).isEnabled());
        assertNull("Missing token has no Copy action",findAction(TOKEN,activity.getString(dev.aicore.app.R.string.rc_token_copy)));
        assertTrue("Actual metadata enables Generate",action(TOKEN,activity.getString(dev.aicore.app.R.string.rc_client_token_generate)).isEnabled());
    }
    private void assertReadOnly(PhoneTunnelCredentialField id) {
        EditText editor=editor(id);assertNull(editor.getKeyListener());assertFalse(editor.isCursorVisible());
        assertFalse(editor.isFocusable());assertFalse(editor.isLongClickable());
        AccessibilityNodeInfo node=editor.createAccessibilityNodeInfo();assertNotNull(node);
        try {
            assertFalse("Read-only semantic field",node.isEditable());
            assertFalse("No public edit affordance",node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT));
        } finally { node.recycle(); }
    }
    private void assertMaskedToken() {
        assertTrue(editor(TOKEN).getTransformationMethod() instanceof PasswordTransformationMethod);
    }
    private void assertSavedMcpEmpty() {
        assertEquals("Unapplied origin must not become an MCP server URL",0,editor(MCP).length());
        assertReadOnly(MCP);
        assertFalse("Empty applied URL cannot copy",action(MCP,activity.getString(dev.aicore.app.R.string.rc_connection_copy)).isEnabled());
    }
    private void assertOtherCredentialsEmpty() {
        assertEquals("No connector manufactured",0,editor(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR).length());
        assertEquals("Client token is not owner key",0,editor(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY).length());
    }
    private void assertDrafts() {
        assertSame("Retained origin editor",retainedOrigin,editor(ORIGIN));
        assertSame("Retained token editor",retainedToken,editor(TOKEN));
        assertEquals("Unapplied origin preserved",DRAFT_ORIGIN,editor(ORIGIN).getText().toString());
        assertTrue("Generated token preserved",generatedToken.contentEquals(editor(TOKEN).getText()));
        assertNull("Reveal survives clipboard failure/retry",editor(TOKEN).getTransformationMethod());
        assertReadOnly(TOKEN);assertSavedMcpEmpty();assertOtherCredentialsEmpty();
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
        View found=findAction(id,label);assertNotNull("Public field action",found);return found;
    }
    private View findAction(PhoneTunnelCredentialField id,String label) {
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
        return found;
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
                assertFalse("Outcome contains no generated token",text.contains(generatedToken));
                assertFalse("Outcome contains no draft origin",text.contains(DRAFT_ORIGIN));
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
        // Draw only the actual feedback subtree; the revealed sandbox token stays
        // outside this bitmap. This is feedback acceptance, not whole-UI rendering.
        snapshotVisibleView(host,field.name()+"-"+(success?"success":"error")+".png",host);
    }
    private void snapshotVisibleView(View target,String name) throws Exception {
        snapshotVisibleView(target,name,activity.getWindow().getDecorView());
    }
    private void snapshotVisibleView(View target,String name,View drawing) throws Exception {
        Rect visible=new Rect();
        assertTrue("Capture actual visible target before expiry",target.isAttachedToWindow()&&target.isShown()
            &&target.hasWindowFocus()&&target.getGlobalVisibleRect(visible)&&!visible.isEmpty());
        View decor=activity.getWindow().getDecorView();
        assertTrue("Capture belongs to the actual owner window",decor.hasWindowFocus()
            &&target.getWindowToken()!=null&&target.getWindowToken()==decor.getWindowToken()
            &&drawing.isAttachedToWindow()&&drawing.hasWindowFocus()&&drawing.getWindowToken()==decor.getWindowToken());
        int width=drawing.getMeasuredWidth(),height=drawing.getMeasuredHeight();
        assertTrue("Native capture has actual measured bounds",width>0&&height>0);
        assertEquals("Measured width is laid out",width,drawing.getWidth());
        assertEquals("Measured height is laid out",height,drawing.getHeight());
        Path file=captureOutput.resolve(name);
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        try {
            drawing.draw(new Canvas(bitmap));
            assertTrue("Target still visible in the captured frame",target.isAttachedToWindow()&&target.isShown()
                &&target.hasWindowFocus()&&target.getWindowToken()==decor.getWindowToken()
                &&target.getGlobalVisibleRect(visible)&&!visible.isEmpty());
            assertEquals("Capture width unchanged",width,drawing.getWidth());
            assertEquals("Capture height unchanged",height,drawing.getHeight());
            try(OutputStream out=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
                assertTrue("Native PNG encoded",bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
            }
        } finally { bitmap.recycle(); }
        System.out.println("CLOUDFLARE_GENERATED_TOKEN PNG="+file+" scope="
            +(drawing==decor?"masked-field-frame":"feedback-subtree-only")+" requiresRootVisualInspection=true");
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
