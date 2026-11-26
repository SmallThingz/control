import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.graphics.Insets;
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
import smallthingz.ui.reverb.ReverbControlScreenController;
import smallthingz.ui.reverb.ReverbControlScreenFrame;
import smallthingz.ui.reverb.ReverbControlScreenSections;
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
 * Reuses Q's resource bootstrap/host classes; only Android native software Canvas rendering.
 * Keyboard/focus coverage belongs to root's separate fixture.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class)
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
        final String id, inputs, label, note, notice, feedback;
        final boolean enabled, running, forget;
        Snapshot(String id, String inputs, String label, boolean enabled, boolean running,
                 String note, String notice, boolean forget, String feedback) {
            this.id=id; this.inputs=inputs; this.label=label; this.enabled=enabled;
            this.running=running; this.note=note; this.notice=notice; this.forget=forget;
            this.feedback=feedback;
        }
    }
    private static final Snapshot[] STATES = {
        new Snapshot("startup-metadata-pending", "HOME; metadataReady=false; controllerRead=null; no session; one eligible target",
                "rc_home_preparing", false, false, null, null, false, null),
        new Snapshot("ready-no-controller", "HOME; metadataReady=true; read=Missing; no pending work; no session; one eligible target",
                "rc_home_start", true, false, null, null, false, null),
        new Snapshot("opening-saved-controller", "HOME; metadataReady=true; read=Ready(bridge); controllerStart!=null; no session",
                "rc_home_preparing", false, false, "rc_controller_saved_bridge", "rc_controller_loading", true, null),
        new Snapshot("load-failed-unavailable", "HOME; metadataReady=true; read=Unavailable; controllerStart=null; message=load_failed; one eligible target",
                "rc_home_start", true, false, "rc_controller_unavailable", "rc_controller_load_failed", true,
                "rc_main_credential_read_failed"),
        new Snapshot("background-restoring", "HOME; pairing=null; appControlOwned=false; restoringSession=true; recovery message=restoring",
                "rc_home_stop", true, true, null, null, false, "rc_background_restoring"),
        new Snapshot("session-restored", "HOME; pairing!=null; restoringSession=false; controller message cleared",
                "rc_home_stop", true, true, null, null, false, null),
        new Snapshot("stopped-ready", "HOME; pairing=null; appControlOwned=false; restoringSession=false; metadataReady=true; read=Missing; one eligible target",
                "rc_home_start", true, false, null, null, false, null)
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
        ActivityController<Activity> controller = null;
        NativeMaterialButtonView primary = null, forget = null;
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
        AtomicInteger starts = new AtomicInteger(), stops = new AtomicInteger(), forgets = new AtomicInteger();
        Snapshot[] current = new Snapshot[] {STATES[0]};
        try {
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
            ReverbControlScreenSections sections = new ReverbControlScreenSections(activity, environment);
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
            forget = widgets.button(text(res,"rc_controller_forget"),false,() -> { forgets.incrementAndGet(); return Unit.INSTANCE; });
            ReverbControlScreenController remembered = sections.controller();
            TextView note = widgets.text("",true,false,NativeTypographyRole.BODY_SMALL);
            note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            remembered.getContent().addView(note);
            remembered.getContent().addView(forget);
            ScrollView controls = new ScrollView(activity);
            // Deliberately labeled substitute: no fabricated command transcript or session contents.
            TextView transcriptFixture = widgets.text("Fixture transcript slot — no commands executed.",false,false,
                    NativeTypographyRole.BODY_MEDIUM);
            frame = new ReverbControlScreenFrame(activity,theme,header,hidden(activity),controls,
                    transcriptFixture,hidden(activity),primary);
            frame.getControlsContent().addView(widgets.text("Public Home state binding fixture",false,true,
                    NativeTypographyRole.TITLE_MEDIUM));
            frame.getControlsContent().addView(remembered.getView());
            frame.getBrowserHost().setVisibility(View.GONE);
            frame.showPrimaryAction(true);
            frame.applySafeInsets(Insets.NONE);
            activity.setContentView(frame);
            final View retainedPrimary = primary, retainedNote = note, retainedController = remembered.getView();
            for (Snapshot state : STATES) {
                current[0]=state;
                String detail = state.note == null ? "" : state.note.equals("rc_controller_saved_bridge")
                        ? res.getString(resource(res,"string",state.note), "https://controller.invalid") : text(res,state.note);
                String notice = state.notice == null ? "" : text(res,state.notice);
                String expectedNote = detail + (!detail.isEmpty() && !notice.isEmpty() ? "\n" : "") + notice;
                widgets.bindButton(primary,state.enabled,true,text(res,state.label));
                widgets.bindButton(forget,true,false,text(res,"rc_controller_forget"));
                controls.setVisibility(state.running ? View.GONE : View.VISIBLE);
                transcriptFixture.setVisibility(state.running ? View.VISIBLE : View.GONE);
                note.setText(expectedNote);
                note.setVisibility(expectedNote.isEmpty() ? View.GONE : View.VISIBLE);
                forget.setVisibility(state.forget ? View.VISIBLE : View.GONE);
                remembered.getView().setVisibility(!expectedNote.isEmpty() || state.forget ? View.VISIBLE : View.GONE);
                layout(activity.getWindow().getDecorView(),380,800);
                layout(frame,380,800);
                assertTrue(frame.isAttachedToWindow());
                assertSame(retainedPrimary,primary); assertSame(retainedNote,note); assertSame(retainedController,remembered.getView());
                assertEquals(text(res,state.label),primary.getLabel().getText().toString());
                assertEquals(state.enabled,primary.isEnabled());
                assertTrue(primary.isShown());
                assertEquals(!state.running,controls.isShown());
                assertEquals(state.running,transcriptFixture.isShown());
                assertEquals(expectedNote,note.getText().toString());
                assertEquals(!state.running && !expectedNote.isEmpty(),note.isShown());
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,note.getAccessibilityLiveRegion());
                Rect content = bounds(frame,frame.getContent()), dock = bounds(frame,frame.getPrimaryActionDock());
                assertTrue(content.height()>0); assertEquals(content.bottom,dock.top); assertEquals(800,dock.bottom);
                int beforeStart=starts.get(), beforeStop=stops.get(), beforeForget=forgets.get();
                boolean primaryHandled=primary.performClick();
                assertEquals("Disabled actions must not invoke fixture callback",state.enabled,primaryHandled);
                assertEquals(beforeStart+(state.enabled && !state.running ? 1:0),starts.get());
                assertEquals(beforeStop+(state.enabled && state.running ? 1:0),stops.get());
                boolean forgetHandled=forget.performClick();
                assertEquals("Hidden recovery action must not invoke callback",state.forget && !state.running,forgetHandled);
                assertEquals(beforeForget+(state.forget && !state.running ? 1:0),forgets.get());
                File png = new File(output,prefix+"-"+state.id+".png");
                nativeDraw(frame,png);
                snapshots.put(new JSONObject().put("id",state.id).put("sourceInputs",state.inputs)
                        .put("labelResource",state.label).put("label",primary.getLabel().getText())
                        .put("primaryEnabled",primary.isEnabled()).put("primaryCallbackHandled",primaryHandled)
                        .put("controlsShown",controls.isShown()).put("transcriptFixtureShown",transcriptFixture.isShown())
                        .put("controllerNote",note.getText()).put("controllerNoteShown",note.isShown())
                        .put("forgetShown",forget.isShown()).put("forgetCallbackHandled",forgetHandled)
                        .put("fixtureStarts",starts.get()).put("fixtureStops",stops.get()).put("fixtureForgets",forgets.get())
                        .put("expectedAppFeedbackResourceNotRendered",state.feedback == null ? JSONObject.NULL : state.feedback)
                        .put("contentBounds",content.toShortString()).put("dockBounds",dock.toShortString())
                        .put("image",png.getName()).put("imageSha256",sha(Files.readAllBytes(png.toPath()))));
            }
            assertEquals(3,starts.get()); assertEquals(2,stops.get()); assertEquals(2,forgets.get());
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
                if(forget!=null)forget.close();
                if(controller!=null)controller.pause().stop().destroy();
            } finally {
                RuntimeEnvironment.setQualifiers(qualifiers); RuntimeEnvironment.setFontScale(font);
                Files.write(reportFile.toPath(),(report.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }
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
