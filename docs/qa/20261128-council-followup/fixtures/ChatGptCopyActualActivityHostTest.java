package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import kotlin.ResultKt;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;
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
import smallthingz.ui.components.NativeGroupLayout;
import smallthingz.ui.components.NativeLabeledTextField;
import smallthingz.ui.reverb.ReverbAppFeedbackHostView;
import smallthingz.ui.reverb.ReverbDesign;
import smallthingz.ui.text.view.ParagraphView;
import smallthingz.ui.platform.AndroidUiDispatcher;
import smallthingz.ui.runtime.MonotonicFrameClock;

/** Source-only successor to the actual Activity copy harness. Only synthetic editor values.
 * All edits/reveal/copy/provider actions use public accessibility nodes; focus uses the
 * retained framework lifecycle adapter. No private product method or state injection.
 * MemoryClipboard is the sole added framework boundary. No Apply, session or OAuth.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class,
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class,
        ChatGptCopyActualActivityHostTest.MemoryClipboard.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ChatGptCopyActualActivityHostTest {
    @Implements(ClipboardManager.class)
    public static class MemoryClipboard {
        static ClipData primary;
        static int writes, clears;
        static boolean throwOnWrite;
        @Resetter public static void reset() { primary=null; writes=0; clears=0; throwOnWrite=false; }
        @Implementation protected void setPrimaryClip(ClipData clip) {
            writes++;
            if (throwOnWrite) throw new SecurityException("synthetic clipboard failure");
            primary=clip;
        }
        @Implementation protected ClipData getPrimaryClip() { return primary; }
        @Implementation protected ClipDescription getPrimaryClipDescription() { return primary==null?null:primary.getDescription(); }
        @Implementation protected boolean hasPrimaryClip() { return primary!=null; }
        @Implementation protected void clearPrimaryClip() { clears++; primary=null; }
    }


    private static final PhoneTunnelCredentialField[] FIELDS={
        PhoneTunnelCredentialField.CHATGPT_ID,PhoneTunnelCredentialField.CHATGPT_KEY};
    private static final String[] VALUES={"synthetic-chatgpt-id-not-a-credential", "synthetic-chatgpt-key-not-a-credential-42"};
    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private ClipboardManager clipboard;
    private final JSONArray observations=new JSONArray();
    @Rule public final TestWatcher receipts=new TestWatcher(){
        @Override protected void succeeded(Description d){save(d,null);}
        @Override protected void failed(Throwable t,Description d){save(d,t);}
        private void save(Description d,Throwable failure){try{
            JSONObject body=new JSONObject().put("test",d.getMethodName())
                .put("status",failure==null?"PASS":"FAIL")
                .put("failureClass",failure==null?JSONObject.NULL:failure.getClass().getName())
                .put("observations",observations).put("actualPhoneActivity",true)
                .put("syntheticCredentialsOnly",true).put("memoryClipboard",true)
                .put("privateProductInvocation",false).put("device",false);
            Files.writeString(Path.of(System.getProperty("control.copy20.output"),d.getMethodName()+".json"),
                body.toString(2)+"\n",StandardOpenOption.CREATE_NEW);
        }catch(Exception e){throw new AssertionError("Retain exact test receipt",e);}}
    };
    @Before public void prepare()throws Exception{
        assertEquals("Separate root execution admission required","true",System.getProperty("control.copy20.rootAdmitted"));
        assertNotNull(System.getProperty("control.copy20.output"));
        MemoryClipboard.reset();root=new ActualPhoneActivityIsolation();
        activity=root.openCommittedLightSettings();
        assertEquals(PhoneActivity.class,activity.getClass());
        activate(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_tunnel_chatgpt));
        await("Actual ChatGPT editors ready",()->findField(FIELDS[0])!=null&&editor(FIELDS[0]).isEnabled()
            &&findField(FIELDS[1])!=null&&editor(FIELDS[1]).isEnabled());
        clipboard=activity.getSystemService(ClipboardManager.class);assertNotNull(clipboard);
        assertNull(clipboard.getPrimaryClip());
        for(PhoneTunnelCredentialField f:FIELDS){assertEquals(0,editor(f).length());assertHidden(f);}
        assertEquals(0,MemoryClipboard.writes);assertNoFeedback();root.verifyIsolation();
    }
    @After public void finish()throws Exception{
        try{if(clipboard!=null){MemoryClipboard.throwOnWrite=false;clipboard.clearPrimaryClip();}}
        finally{try{if(root!=null)try{root.verifyIsolation();}finally{root.close();}}
            finally{MemoryClipboard.reset();}}
    }
    @Test public void chatGptIdAndKeyCopyExactSensitiveWithTransientFeedback()throws Exception{
        fill();
        for(PhoneTunnelCredentialField f:FIELDS){
            int before=MemoryClipboard.writes;
            assertFalse("Hidden copy is not admitted",semanticEnabled(copyAction(f)));
            activate(revealAction(f,false));assertEquals("Reveal never copies",before,MemoryClipboard.writes);
            assertNull(editor(f).getTransformationMethod());
            activate(copyAction(f));assertEquals(before+1,MemoryClipboard.writes);
            ClipData clip=clipboard.getPrimaryClip();assertNotNull(clip);
            assertEquals(1,clip.getItemCount());assertTrue(clip.getDescription().hasMimeType("text/plain"));
            assertTrue(activity.getString(f.getLabel()).contentEquals(clip.getDescription().getLabel()));
            assertTrue("Exact field value, not a masked string or the sibling",expected(f).contentEquals(clip.getItemAt(0).getText()));
            assertNotNull(clip.getDescription().getExtras());
            assertTrue(clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE",false));
            assertSuccessExpires(f);assertSame("Feedback expiry retains copied value",clip,clipboard.getPrimaryClip());
            assertEquals("Copy never clears clipboard",0,MemoryClipboard.clears);assertValues();
        }
    }
    @Test public void chatGptCopyRejectedWhenHiddenEmptyUnfocusedOrWrongProvider()throws Exception{
        clipboard.setPrimaryClip(ClipData.newPlainText("fixture sentinel","synthetic-sentinel"));
        ClipData sentinel=clipboard.getPrimaryClip();
        // Empty before any reveal. Candidate must expose the disabled copy action.
        for(PhoneTunnelCredentialField f:FIELDS)reject(copyAction(f),sentinel,"empty-initial");
        fill();
        for(PhoneTunnelCredentialField f:FIELDS){
            reject(copyAction(f),sentinel,"hidden");
            activate(revealAction(f,false));View retained=copyAction(f);
            activate(revealAction(f,true));assertHidden(f);reject(retained,sentinel,"hidden-after-reveal");
            activate(revealAction(f,false));retained=copyAction(f);
            edit(f,"");reject(retained,sentinel,"empty-after-reveal");edit(f,expected(f));
            ensureRevealed(f);
        }
        View[] stale={copyAction(FIELDS[0]),copyAction(FIELDS[1])};
        root.changeWindowFocus(activity,false);assertFalse(activity.hasWindowFocus());
        for(int i=0;i<FIELDS.length;i++){assertHidden(FIELDS[i]);reject(stale[i],sentinel,"window-unfocused");}
        root.changeWindowFocus(activity,true);
        for(PhoneTunnelCredentialField f:FIELDS){assertHidden(f);ensureRevealed(f);}
        stale=new View[]{copyAction(FIELDS[0]),copyAction(FIELDS[1])};
        activate(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_tunnel_cloudflare));
        assertNull("Old ChatGPT form is no longer public",findField(FIELDS[0]));
        for(View old:stale)reject(old,sentinel,"wrong-provider");
        activate(PhoneActivityPublicUi.action(activity,dev.aicore.app.R.string.rc_tunnel_chatgpt));
        assertValues();assertSame(sentinel,clipboard.getPrimaryClip());assertNoFeedback();
        for(PhoneTunnelCredentialField f:FIELDS){
            ensureRevealed(f);int before=MemoryClipboard.writes;activate(copyAction(f));
            assertEquals("Fresh public copy recovers",before+1,MemoryClipboard.writes);
            assertTrue(expected(f).contentEquals(clipboard.getPrimaryClip().getItemAt(0).getText()));
            assertSuccessExpires(f);
        }
    }
    private void fill()throws Exception{for(PhoneTunnelCredentialField f:FIELDS)edit(f,expected(f));}
    private void assertValues(){for(PhoneTunnelCredentialField f:FIELDS)assertTrue(expected(f).contentEquals(editor(f).getText()));}
    private String expected(PhoneTunnelCredentialField f){return f==FIELDS[0]?VALUES[0]:VALUES[1];}
    private void assertHidden(PhoneTunnelCredentialField f){assertTrue(editor(f).getTransformationMethod() instanceof PasswordTransformationMethod);}
    private boolean semanticEnabled(View v){AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();assertNotNull(n);try{return n.isEnabled();}finally{n.recycle();}}
    private void reject(View action,ClipData sentinel,String reason)throws Exception{
        int writes=MemoryClipboard.writes,clears=MemoryClipboard.clears;
        if(action.isShown()&&action.hasWindowFocus())assertFalse("Visible negative action must be disabled: "+reason,semanticEnabled(action));
        // Deliberately retain and dispatch the real public node to challenge stale admission.
        action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null);root.settleLayout(activity);
        assertEquals(reason,writes,MemoryClipboard.writes);assertEquals(reason,clears,MemoryClipboard.clears);
        assertSame(reason,sentinel,clipboard.getPrimaryClip());assertNoFeedback();
        observations.put(new JSONObject().put("rejected",reason).put("clipboardUnchanged",true));
    }
    private void ensureRevealed(PhoneTunnelCredentialField f)throws Exception{
        if(editor(f).getTransformationMethod()!=null)activate(revealAction(f,false));
        assertNull(editor(f).getTransformationMethod());
    }
    private void activate(View action)throws Exception{
        assertTrue(action.isAttachedToWindow());assertTrue(action.isShown());assertTrue(action.isEnabled());assertTrue(action.hasWindowFocus());
        assertTrue("Production bound semantic action",action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));
        root.settleLayout(activity);
    }
    private void edit(PhoneTunnelCredentialField field,String synthetic)throws Exception{
        EditText e=editor(field);assertTrue(e.isEnabled());assertNotNull(e.getKeyListener());
        assertTrue(e.requestFocus());root.settleLayout(activity);
        Bundle args=new Bundle();args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,synthetic);
        assertTrue("Production editor set-text action",e.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args));
        root.settleLayout(activity);assertTrue("Actual retained edit",synthetic.contentEquals(editor(field).getText()));
    }
    private void await(String message,BooleanSupplier condition)throws Exception{
        for(int i=0;i<12;i++){if(condition.getAsBoolean())return;root.settleLayout(activity);}
        assertTrue(message,condition.getAsBoolean());
    }
    private NativeLabeledTextField findField(PhoneTunnelCredentialField field){
        String wanted=activity.getString(field.getLabel());NativeLabeledTextField found=null;
        for(View v:PhoneActivityPublicUi.views(PhoneActivityPublicUi.decor(activity)))if(v instanceof NativeLabeledTextField&&v.isShown()){
            NativeLabeledTextField f=(NativeLabeledTextField)v;
            AccessibilityNodeInfo n=f.getEditor().createAccessibilityNodeInfo();if(n==null)continue;
            boolean matches;try{matches=n.getHintText()!=null&&wanted.contentEquals(n.getHintText());}finally{n.recycle();}
            if(matches){assertNull("Unique labeled field",found);found=f;}
        }
        return found;
    }
    private NativeLabeledTextField field(PhoneTunnelCredentialField id){NativeLabeledTextField f=findField(id);assertNotNull("Public labeled field",f);return f;}
    private EditText editor(PhoneTunnelCredentialField field){return field(field).getEditor();}
    private View fieldAction(PhoneTunnelCredentialField field,int label){return fieldAction(field,activity.getString(label));}
    private View fieldAction(PhoneTunnelCredentialField field,String label){
        View found=null;
        for(View v:PhoneActivityPublicUi.views(field(field).getTrailingHost())){
            if(!v.isShown())continue;AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();if(n==null)continue;
            boolean match;try{
                match=(label.contentEquals(n.getContentDescription()==null?"":n.getContentDescription())||label.contentEquals(n.getText()==null?"":n.getText()))
                    &&(n.isClickable()||n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                        ||"android.widget.Button".contentEquals(n.getClassName()==null?"":n.getClassName()));
            }finally{n.recycle();}
            if(match){assertNull("Unique semantic field action",found);found=v;}
        }
        assertNotNull("Public semantic field action",found);return found;
    }

    private View copyAction(PhoneTunnelCredentialField f){return fieldAction(f,dev.aicore.app.R.string.rc_connection_copy);}
    private View revealAction(PhoneTunnelCredentialField f,boolean revealed){return fieldAction(f,
        activity.getString(revealed?dev.aicore.app.R.string.rc_tunnel_hide_field:dev.aicore.app.R.string.rc_tunnel_show_field,
            activity.getString(f.getLabel())));}
    private List<ReverbAppFeedbackHostView> feedbackHosts(){
        List<ReverbAppFeedbackHostView> result=new ArrayList<>();
        for(View v:PhoneActivityPublicUi.views(PhoneActivityPublicUi.decor(activity)))
            if(v instanceof ReverbAppFeedbackHostView&&v.isAttachedToWindow()&&v.isShown())result.add((ReverbAppFeedbackHostView)v);
        return result;
    }
    private void assertNoFeedback(){assertTrue("No copy feedback for rejected action",feedbackHosts().isEmpty());}
    private void assertSuccessExpires(PhoneTunnelCredentialField field)throws Exception{
        ClipData current=clipboard.getPrimaryClip();assertNotNull(current);
        assertEquals(1,current.getItemCount());
        assertTrue(expected(field).contentEquals(current.getItemAt(0).getText()));
        assertNotNull(current.getDescription().getExtras());
        assertTrue(current.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE",false));
        List<ReverbAppFeedbackHostView> hosts=feedbackHosts();assertEquals(1,hosts.size());
        ReverbAppFeedbackHostView host=hosts.get(0);int labels=0;NativeGroupLayout surface=null;
        String label=activity.getString(dev.aicore.app.R.string.rc_token_copied);
        for(View v:PhoneActivityPublicUi.views(host)){
            if(v instanceof ParagraphView){String text=((ParagraphView)v).getText();if(label.equals(text))labels++;
                for(String value:VALUES)assertFalse("Feedback never exposes fixture credentials",text.contains(value));}
            if(v instanceof NativeGroupLayout){assertNull(surface);surface=(NativeGroupLayout)v;}
        }
        assertEquals("Exact transient success label",1,labels);assertNotNull(surface);
        NativeColorScheme palette=ReverbDesign.INSTANCE.getAppearance().resolveColorScheme(activity,false);
        assertEquals("Success tone",palette.getPrimaryContainer(),surface.getPaintedFillColor());
        AccessibilityManager manager=activity.getSystemService(AccessibilityManager.class);
        long timeout=manager==null?2800L:Math.max(2800L,manager.getRecommendedTimeoutMillis(2800,AccessibilityManager.FLAG_CONTENT_TEXT));
        observations.put(new JSONObject().put("field",field.name()).put("exactCopy",true).put("sensitiveFlag",true));
        assertActualExpiry(host,field,true,timeout);
    }
    private void assertActualExpiry(ReverbAppFeedbackHostView host,PhoneTunnelCredentialField field,
            boolean success,long timeout)throws Exception{
        // The unchanged AndroidUiDispatcher is not Delay: the controller's delay uses
        // DefaultExecutor's real monotonic timer. Virtual Handler time is insufficient.
        // Observe the actual renderer and the SAME public Main frame clock first; do
        // not infer either controller frame barrier from elapsed virtual milliseconds.
        boolean wasPaused=ShadowChoreographer.isPaused();
        long gateStarted=System.nanoTime(),gateDeadline=gateStarted+2_000_000_000L;
        try{
            ShadowChoreographer.setPaused(true); // Bounded standard16ms framework frame stepping.
            while((host.getWidth()==0||host.getHeight()==0)&&System.nanoTime()<gateDeadline)
                pumpActualTime();
            assertTrue("Actual visible feedback renderer has positive extent",
                host.isAttachedToWindow()&&host.isShown()&&host.hasWindowFocus()
                    &&host.getWidth()>0&&host.getHeight()>0);
            long first=awaitMainFrame(gateDeadline),second=awaitMainFrame(gateDeadline);
            assertTrue("Two distinct actual Main frame-clock deliveries",second>first);
            assertTrue("Feedback remains visible after its frame barrier",
                host.isAttachedToWindow()&&host.isShown()&&host.hasWindowFocus());
            long started=System.nanoTime();
            JSONObject proof=new JSONObject().put("phase","actual-expiry-gate")
                .put("field",field.name()).put("success",success)
                .put("rendererWidth",host.getWidth()).put("rendererHeight",host.getHeight())
                .put("mainFrame1Nanos",first).put("mainFrame2Nanos",second)
                .put("visibleGateWallMillis",(started-gateStarted)/1_000_000L)
                .put("accessibleTimeoutMillis",timeout).put("dispatchMarginMillis",1500);
            observations.put(proof);
            // The deadline starts AFTER observed visible-frame progress. The finite
            // margin covers scheduling/dispatch; it does not replace or dismiss expiry.
            long deadline=started+(timeout+1500L)*1_000_000L;
            while(!feedbackHosts().isEmpty()&&System.nanoTime()<deadline)pumpActualTime();
            proof.put("expiryWaitWallMillis",(System.nanoTime()-started)/1_000_000L);
            root.settleLayout(activity);assertNoFeedback();
            proof.put("actualOverlayRemoved",true);
        }finally{ShadowChoreographer.setPaused(wasPaused);}
    }
    private void pumpActualTime()throws Exception{
        Thread.sleep(16);root.advanceUiTime(activity,16);
        assertTrue("Expiry observation keeps actual window focused",activity.hasWindowFocus());
    }
    private long awaitMainFrame(long deadline)throws Exception{
        CoroutineContext context=AndroidUiDispatcher.Companion.getMain();
        MonotonicFrameClock clock=context.get(MonotonicFrameClock.Key);
        assertNotNull("Actual AndroidUiDispatcher.Main frame clock",clock);
        final class Probe implements Continuation<Long>{
            boolean completed;long nanos;
            @Override public CoroutineContext getContext(){return context;}
            @Override public void resumeWith(Object result){
                ResultKt.throwOnFailure(result);nanos=((Long)result).longValue();completed=true;
            }
        }
        Probe probe=new Probe();
        Object result=clock.withFrameNanos(nanos->nanos,probe);
        if(result!=IntrinsicsKt.getCOROUTINE_SUSPENDED())probe.resumeWith(result);
        while(!probe.completed&&System.nanoTime()<deadline)pumpActualTime();
        assertTrue("Actual Main frame callback delivered before bounded visible gate",probe.completed);
        return probe.nanos;
    }
}
