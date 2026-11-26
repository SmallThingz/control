import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import java.time.Duration;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Unit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.components.NativeMaterialButtonView;
import smallthingz.ui.components.NativeTopBarInsets;
import smallthingz.ui.reverb.ReverbApplicationWidgets;
import smallthingz.ui.reverb.ReverbBrowserChromeControlsScroll;
import smallthingz.ui.reverb.ReverbControlScreenFrame;
import smallthingz.ui.reverb.ReverbEnvironment;
import smallthingz.ui.reverb.ReverbHeaderAction;
import smallthingz.ui.reverb.ReverbProductIdentity;
import smallthingz.ui.reverb.ReverbProductTopBar;
import smallthingz.ui.reverb.ReverbTheme;
import smallthingz.ui.text.NativeTypographyRole;

/**
 * Public shared-view state-rebinding fixture, NOT a PhoneActivity test.
 * Snapshot expectations are manually mapped from source73; no production state reducer,
 * service, storage, credentials, transcript implementation or feedback queue is executed.
 * Settings controller details/notes/Forget are deliberately absent from Home.
 * Reuses Q's resource bootstrap/host classes; only Android native software Canvas rendering.
 * Keyboard/focus coverage belongs to root's separate fixture.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, instrumentedPackages={"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeStateRenderTest {
    private static final String PACKAGE = "app.smallthingz.control";
    private static final String APK_SHA = "1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50";
    private static final String SOURCE = "73f19a26a73021fbe82a989a889b555634d741b6";
    private static final String LIBRARY = "cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3";

    // Literal expectations, not a duplicate implementation of PhoneActivity's reducer.
    // Inputs are descriptions only; each state is explicitly applied by the fixture.
    private static final class Snapshot {
        final String id, inputs, label, feedback;
        final boolean enabled, running;
        Snapshot(String id, String inputs, String label, boolean enabled, boolean running, String feedback) {
            this.id=id; this.inputs=inputs; this.label=label; this.enabled=enabled;
            this.running=running; this.feedback=feedback;
        }
    }
    private static final Snapshot[] STATES = {
        new Snapshot("startup-metadata-pending", "HOME; metadataReady=false; controllerRead=null; no session; one eligible target",
                "rc_home_preparing", false, false, null),
        new Snapshot("ready-no-controller", "HOME; metadataReady=true; read=Missing; no pending work; no session; one eligible target",
                "rc_home_start", true, false, null),
        new Snapshot("opening-local-controller", "HOME; metadataReady=true; read=Ready(ON_DEVICE_MCP); preparedToken=null; controllerStart!=null; no session; start(local=true) admitted and tunnel configured",
                "rc_home_preparing", false, false, null),
        new Snapshot("load-failed-ready", "HOME; metadataReady=true; controllerStart=null; load failed; subsequent metadata read settled; no session; one eligible target; other opening flags false",
                "rc_home_start", true, false, "rc_main_credential_read_failed"),
        new Snapshot("background-restoring", "HOME; pairing=null; appControlOwned=false; restoringSession=true; recovery message=restoring",
                "rc_home_stop", true, true, "rc_background_restoring"),
        new Snapshot("session-restored", "HOME; pairing!=null; restoringSession=false",
                "rc_home_stop", true, true, null),
        new Snapshot("stopped-ready", "HOME; pairing=null; appControlOwned=false; restoringSession=false; metadataReady=true; read=Missing; one eligible target",
                "rc_home_start", true, false, null)
    };

    @Test public void publicHomeStateRebindingDay() throws Exception { sequence(false); }
    @Test public void publicHomeStateRebindingNight() throws Exception { sequence(true); }

    private void sequence(boolean dark) throws Exception {
        File output = new File(required("control.home.outputDir"));
        assertTrue(output.isDirectory() || output.mkdirs());
        File apk = new File(required("control.home.resourceApk"));
        assertEquals(35760467L, apk.length());
        assertEquals(APK_SHA, sha(Files.readAllBytes(apk.toPath())));
        // Root independently retains test_config.properties and the current shared JAR hash.
        String qualifiers = RuntimeEnvironment.getQualifiers();
        float font = RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale;
        boolean paused=ShadowChoreographer.isPaused(); Duration delay=ShadowChoreographer.getFrameDelay();
        ActivityController<Activity> controller = null;
        NativeMaterialButtonView primary = null;
        ReverbProductTopBar header = null;
        ReverbControlScreenFrame frame = null;
        String prefix = "home-state-" + (dark ? "night" : "day");
        File reportFile = new File(output, prefix + ".json");
        assertFalse("Fresh state report required", reportFile.exists());
        JSONObject report = new JSONObject().put("status", "started").put("sourceContract", SOURCE)
                .put("sharedUiExpectedCommit", LIBRARY).put("resourceApkExpectedSha256", APK_SHA)
                .put("wholePhoneActivity", false).put("serviceExecution", false)
                .put("deviceExecution", false).put("keyboardOrFocusCoverage", false)
                .put("feedbackOverlayRendered", false).put("nativeSoftwareCanvas", true)
                .put("viewportDp", new JSONArray(new int[] {380,800})).put("densityDpi",160).put("fontScale",1);
        JSONArray snapshots = new JSONArray(); report.put("snapshots", snapshots);
        AtomicInteger starts = new AtomicInteger(), stops = new AtomicInteger();
        Snapshot[] current = new Snapshot[] {STATES[0]};
        try {
            ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            RuntimeEnvironment.setQualifiers("en-rUS-w380dp-h800dp-port-" + (dark ? "night" : "notnight") + "-160dpi");
            RuntimeEnvironment.setFontScale(1f);
            controller = Robolectric.buildActivity(Activity.class);
            Activity activity = controller.get();
            activity.setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
            controller.create().start().resume().visible();
            Resources res = activity.getResources();
            assertEquals(160, res.getConfiguration().densityDpi);
            ReverbEnvironment environment = new ReverbEnvironment(activity, dark);
            ReverbTheme theme = environment.getTheme();
            ReverbApplicationWidgets widgets = new ReverbApplicationWidgets(activity, environment.forSettings().getTheme());
            header = new ReverbProductTopBar(activity, theme, null);
            header.bind(theme, new ReverbProductIdentity.Launcher(resource(res,"mipmap","ic_launcher"),null,true),
                    text(res,"rc_about_control"), () -> Unit.INSTANCE,
                    new ReverbHeaderAction(text(res,"rc_open_browser"), () -> Unit.INSTANCE,true,null),
                    new ReverbHeaderAction(text(res,"rc_settings_title"), () -> Unit.INSTANCE,true,null),
                    new NativeTopBarInsets(0,0,0), Collections.emptyList());
            primary = widgets.button(text(res,"rc_home_start"),true,() -> {
                if (current[0].running) stops.incrementAndGet(); else starts.incrementAndGet();
                return Unit.INSTANCE;
            });
            ReverbBrowserChromeControlsScroll controls = new ReverbBrowserChromeControlsScroll(activity, theme);
            // Deliberately labeled substitute: no fabricated command transcript or session contents.
            TextView transcriptFixture = widgets.text("Fixture transcript slot — no commands executed.",false,false,
                    NativeTypographyRole.BODY_MEDIUM);
            frame = new ReverbControlScreenFrame(activity,theme,header,hidden(activity),controls,
                    transcriptFixture,hidden(activity),primary);
            frame.getControlsContent().addView(widgets.text("Public Home state binding fixture",false,true,
                    NativeTypographyRole.TITLE_MEDIUM));
            frame.getBrowserHost().setVisibility(View.GONE);
            frame.showPrimaryAction(true);
            frame.applySafeInsets(Insets.NONE);
            activity.setContentView(frame);
            layout(activity.getWindow().getDecorView(),380,800); layout(frame,380,800); settle(); controller.windowFocusChanged(true); settle();
            final View retainedPrimary = primary;
            for (Snapshot state : STATES) {
                current[0]=state;
                widgets.bindButton(primary,state.enabled,true,text(res,state.label));
                controls.setVisibility(state.running ? View.GONE : View.VISIBLE);
                transcriptFixture.setVisibility(state.running ? View.VISIBLE : View.GONE);
                layout(activity.getWindow().getDecorView(),380,800);
                layout(frame,380,800); settle();
                assertTrue(frame.isAttachedToWindow());
                assertSame(retainedPrimary,primary);
                assertEquals(text(res,state.label),primary.getLabel().getText().toString());
                assertEquals(state.enabled,primary.isEnabled());
                assertTrue(primary.isShown());
                assertEquals(!state.running,controls.isShown());
                assertEquals(state.running,transcriptFixture.isShown());
                Rect content = bounds(frame,frame.getContent()), dock = bounds(frame,frame.getPrimaryActionDock());
                assertTrue(content.height()>0); assertEquals(content.bottom,dock.top); assertEquals(800,dock.bottom);
                int beforeStart=starts.get(), beforeStop=stops.get();
                boolean primaryHandled=primary.performClick();
                assertEquals("Disabled actions must not invoke fixture callback",state.enabled,primaryHandled);
                assertEquals(beforeStart+(state.enabled && !state.running ? 1:0),starts.get());
                assertEquals(beforeStop+(state.enabled && state.running ? 1:0),stops.get());
                File png = new File(output,prefix+"-"+state.id+".png");
                settle(); nativeDraw(frame,png);
                snapshots.put(new JSONObject().put("id",state.id).put("sourceInputs",state.inputs)
                        .put("labelResource",state.label).put("label",primary.getLabel().getText())
                        .put("primaryEnabled",primary.isEnabled()).put("primaryCallbackHandled",primaryHandled)
                        .put("controlsShown",controls.isShown()).put("transcriptFixtureShown",transcriptFixture.isShown())
                        .put("fixtureStarts",starts.get()).put("fixtureStops",stops.get())
                        .put("expectedAppFeedbackResourceNotRendered",state.feedback == null ? JSONObject.NULL : state.feedback)
                        .put("contentBounds",content.toShortString()).put("dockBounds",dock.toShortString())
                        .put("image",png.getName()).put("imageSha256",sha(Files.readAllBytes(png.toPath()))));
            }
            assertEquals(3,starts.get()); assertEquals(2,stops.get());
            report.put("status","assertions_passed").put("stateCount",STATES.length)
                    .put("limits","Explicit presentation snapshots and fixture callbacks only. No PhoneActivity binding execution, "
                            +"storage/workers/services, genuine transcript, feedback queue/overlay/lifetime, recovery admission, "
                            +"keyboard/focus, TalkBack, GPU/PixelCopy, launcher pipeline or signed-app runtime qualification.");
        } catch (Exception | AssertionError failure) {
            report.put("status","failed").put("failure",failure.toString()); throw failure;
        } finally {
            try {
                if(header!=null)header.closeAbout();
                if(frame!=null)frame.cancelTransition();
                if(primary!=null)primary.close();
                if(controller!=null)controller.pause().stop().destroy();
            } finally {
                ShadowChoreographer.setPaused(paused); ShadowChoreographer.setFrameDelay(delay);
                RuntimeEnvironment.setQualifiers(qualifiers); RuntimeEnvironment.setFontScale(font);
                Files.write(reportFile.toPath(),(report.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }
    private static void settle() { for(int i=0;i<16;i++) ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16)); }
    private static View hidden(Activity a) { View v=new View(a);v.setVisibility(View.GONE);return v; }
    private static int resource(Resources r,String type,String name) {
        int id=r.getIdentifier(name,type,PACKAGE);assertTrue("Missing actual packaged resource "+name,id!=0);return id;
    }
    private static String text(Resources r,String name) { return r.getString(resource(r,"string",name)); }
    private static void layout(View v,int w,int h) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);
    }
    private static Rect bounds(ViewGroup root,View v) {
        Rect r=new Rect(0,0,v.getWidth(),v.getHeight());root.offsetDescendantRectToMyCoords(v,r);return r;
    }
    private static void nativeDraw(View view,File file) throws Exception {
        assertFalse("Fresh capture required",file.exists());assertTrue(view.getWidth()>0 && view.getHeight()>0);
        Bitmap bitmap=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas=new Canvas(bitmap);assertFalse(canvas.isHardwareAccelerated());view.draw(canvas);
            try(FileOutputStream stream=new FileOutputStream(file)) {assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}
        } finally {bitmap.recycle();}
    }
    private static String required(String name) {String v=System.getProperty(name);assertTrue("Root supplies -D"+name,v!=null&&!v.trim().isEmpty());return v;}
    private static String sha(byte[] data) throws Exception {StringBuilder s=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(data))s.append(String.format("%02x",b&255));return s.toString();}
}
