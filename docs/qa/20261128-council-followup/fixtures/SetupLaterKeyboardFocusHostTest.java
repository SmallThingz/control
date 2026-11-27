package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.Manifest;
import android.app.Activity;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowActivity;
import smallthingz.ui.reverb.onboarding.OnboardingFooterView;
import dev.aicore.app.R;

/** One new route-edge experiment. Actual Activity; unchanged retained isolation/keyboard helpers.
 * No product reflection, focus assignment, focusSearch, child indices, or direct click dispatch.
 * An immediate null focus after route replacement is recorded, not declared a product failure:
 * the decisive contract is ordinary Tab recovery and activation of a public Home destination.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=android.app.Application.class,
    instrumentedPackages={"smallthingz.ui.animation.view"},
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class SetupLaterKeyboardFocusHostTest {
    private static final String APP="139ad206814ddbbf68b160ccb6454da620b0a514";
    private static final String SHARED="a7a746365a64c86733062ce59218cd3c56e9619b";
    private static final String METHOD="setupLaterRetiresFooterAndTabActivatesHomeSettings";
    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private HomeKeyboardFocusProbe keyboard;
    private final JSONArray events=new JSONArray();
    private final JSONObject receipt=new JSONObject();
    @Rule public final TestWatcher result=new TestWatcher(){
        @Override protected void succeeded(Description d){save(null);}
        @Override protected void failed(Throwable t,Description d){save(t);}
        private void save(Throwable failure){try{
            receipt.put("method",METHOD).put("source",APP).put("library",SHARED)
                .put("status",failure==null?"PASS":"FAIL")
                .put("failure",failure==null?JSONObject.NULL:failure.toString()).put("events",events)
                .put("actualPhoneActivity",true).put("viewportDp",new JSONArray(new int[]{380,720}))
                .put("densityDpi",160).put("fontScale",1).put("layoutDirection","LTR")
                .put("physicalKeyboardOrImeAcceptance",false).put("osGrants",false)
                .put("networkOrBackendAcceptance",false).put("productionEdited",false);
            Path output=Path.of(Objects.requireNonNull(System.getProperty("control.laterFocus.output")));
            assertTrue("Guard creates only the admitted case output",Files.isDirectory(output));
            Files.writeString(output.resolve(METHOD+".json"),receipt.toString(2)+"\n",StandardOpenOption.CREATE_NEW);
        }catch(Exception e){throw new AssertionError("Retain the actual outcome",e);}}
    };
    @After public void close()throws Exception{
        if(keyboard!=null)keyboard.close();
        if(root!=null)try{root.verifyIsolation();}finally{root.close();}
    }

    @Test public void setupLaterRetiresFooterAndTabActivatesHomeSettings()throws Exception{
        // Root supplies the current strict verifier; the 805/d550 verifiers cannot qualify 139ad206.
        JSONObject verified=VerifyHome15Freeze.verify();
        assertEquals(APP,verified.getJSONObject("candidate").getString("app_revision"));
        assertEquals(SHARED,verified.getJSONObject("candidate").getString("shared_revision"));
        receipt.put("compiledFreeze",verified);
        root=new ActualPhoneActivityIsolation();
        activity=root.openFreshOnboarding("LIGHT",1f,380,720);
        keyboard=new HomeKeyboardFocusProbe(activity,root,events,METHOD);
        settle();
        ShadowActivity.PermissionsRequest initial=Shadows.shadowOf(activity).getLastRequestedPermission();
        assertNotNull("Actual initial notification request",initial);
        assertArrayEquals(new String[]{Manifest.permission.POST_NOTIFICATIONS},initial.requestedPermissions);
        ShadowActivity.IntentForResult request=Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(request);assertEquals(initial.requestCode,request.requestCode);
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS",request.intent.getAction());
        assertArrayEquals(initial.requestedPermissions,request.intent.getStringArrayExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES"));
        // Deliver the captured framework cancellation, never grant or call the private route.
        Shadows.shadowOf(activity).receiveResult(request.intent,Activity.RESULT_CANCELED,null);
        settle();
        View next=PhoneActivityPublicUi.action(activity,R.string.rc_onboarding_continue);
        reachByTab(next);keyboard.key(KeyEvent.KEYCODE_DPAD_CENTER,0);settle();
        assertFalse(activity.getSharedPreferences("rc.onboarding",0).getBoolean("complete",false));
        View later=PhoneActivityPublicUi.action(activity,R.string.rc_onboarding_connection_later);
        OnboardingFooterView footer=null;
        for(View v:PhoneActivityPublicUi.views(decor()))if(v instanceof OnboardingFooterView&&v.isShown()){
            assertNull("Exactly one shown shared footer",footer);footer=(OnboardingFooterView)v;
        }
        assertNotNull(footer);assertTrue(descendant(later,footer));
        reachByTab(later);
        assertSame("Actual keyboard owns the labelled Later action",later,decor().findFocus());
        events.put(new JSONObject().put("stage","before-later").put("focus",identity(decor().findFocus())));
        keyboard.key(KeyEvent.KEYCODE_DPAD_CENTER,0);settle();
        assertTrue("Later reaches actual Home",PhoneActivityPublicUi.isHome(activity));
        assertTrue(activity.getSharedPreferences("rc.onboarding",0).getBoolean("complete",false));
        assertFalse("Shared setup footer retired",footer.isShown());
        assertFalse("Retired Later cannot remain keyboard-focused",later.hasFocus());
        events.put(new JSONObject().put("stage","home-before-first-tab").put("focus",identity(decor().findFocus())));

        // This first Tab must recover a live Home owner even if Android cleared focus on GONE.
        keyboard.key(KeyEvent.KEYCODE_TAB,0);settle();
        List<View> eligible=homeEligible();
        View first=checkedHomeOwner(eligible,footer);
        events.put(new JSONObject().put("stage","home-after-first-tab").put("focus",identity(first)));
        View settings=PhoneActivityPublicUi.action(activity,R.string.rc_settings_title);
        assertTrue("Settings is independently in public eligible census",eligible.contains(settings));
        Set<View> seen=Collections.newSetFromMap(new IdentityHashMap<View,Boolean>());
        for(int steps=0;decor().findFocus()!=settings;steps++){
            View current=checkedHomeOwner(eligible,footer);
            assertTrue("Tab must reach Settings before trapping/repeating",seen.add(current));
            assertTrue("Bounded by actual eligible Home controls",steps<eligible.size());
            keyboard.key(KeyEvent.KEYCODE_TAB,0);settle();
            checkedHomeOwner(eligible,footer);
            events.put(new JSONObject().put("stage","home-tab").put("focus",identity(decor().findFocus())));
        }
        assertSame(settings,decor().findFocus());
        keyboard.key(KeyEvent.KEYCODE_DPAD_CENTER,0);settle();
        assertTrue("Keyboard activation reaches ordinary Settings",PhoneActivityPublicUi.isSettings(activity));
        assertNotNull(PhoneActivityPublicUi.findAction(activity,R.string.rc_back_to_control));
        assertNull("Completed setup does not resurrect Later",PhoneActivityPublicUi.findAction(activity,R.string.rc_onboarding_connection_later));
        assertFalse(footer.isShown());
        assertSame("No extra permission request",initial,Shadows.shadowOf(activity).getLastRequestedPermission());
        root.verifyIsolation();
        events.put(new JSONObject().put("stage","settings-activated").put("homeSettingsKeyboardActivation",true)
            .put("footerResurrected",false).put("backendStarted",false));
    }
    private View decor(){return activity.getWindow().getDecorView();}
    private void settle()throws Exception{root.settleLayout(activity);root.advanceUiTime(activity,64);}
    private void reachByTab(View target)throws Exception{
        assertTrue(target.isShown()&&target.isEnabled()&&target.isFocusable());
        int limit=decor().getFocusables(View.FOCUS_FORWARD).size()+2;
        for(int n=0;n<limit&&decor().findFocus()!=target;n++){
            keyboard.key(KeyEvent.KEYCODE_TAB,0);settle();
        }
        assertSame("Tab reaches public labelled action without assigning focus",target,decor().findFocus());
        assertVisible(target);
    }
    private List<View> homeEligible(){
        List<View> result=new ArrayList<>();
        for(View v:decor().getFocusables(View.FOCUS_FORWARD))
            if(v.isAttachedToWindow()&&v.isShown()&&v.isEnabled()&&v.isFocusable()&&!result.contains(v))result.add(v);
        return result;
    }
    private View checkedHomeOwner(List<View> expected,View retiredFooter)throws Exception{
        assertTrue(PhoneActivityPublicUi.isHome(activity));
        View current=decor().findFocus();
        events.put(new JSONObject().put("stage","home-owner-observed").put("focus",identity(current)));
        assertNotNull("First/subsequent Tab must produce a Home keyboard owner",current);
        assertTrue("No hidden/disabled/noninteractive keyboard owner",expected.contains(current));
        assertFalse("No focus inside retired footer",descendant(current,retiredFooter));
        assertEquals("Navigation cannot silently remove/rebind Home controls",new HashSet<>(expected),new HashSet<>(homeEligible()));
        assertTrue(current.hasWindowFocus());assertVisible(current);return current;
    }
    private static boolean descendant(View v,View parent){
        for(View p=v;p!=null;p=p.getParent() instanceof View?(View)p.getParent():null)if(p==parent)return true;
        return false;
    }
    private void assertVisible(View view){
        Rect rect=new Rect();assertTrue("Focused owner has visible pixels",view.getGlobalVisibleRect(rect));
        assertFalse(rect.isEmpty());
        for(View p=view;p!=null;p=p.getParent() instanceof View?(View)p.getParent():null)assertTrue(p.getAlpha()>0f);
    }
    private JSONObject identity(View view)throws Exception{
        if(view==null)return new JSONObject().put("owner","NONE");
        JSONObject out=new JSONObject().put("type",view.getClass().getName()).put("shown",view.isShown())
            .put("enabled",view.isEnabled()).put("focusable",view.isFocusable()).put("attached",view.isAttachedToWindow());
        AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();
        if(node!=null)try{out.put("role",String.valueOf(node.getClassName()));}finally{node.recycle();}
        // Only public action labels; never dump editor/credential contents or private indices.
        for(int label:new int[]{R.string.rc_onboarding_continue,R.string.rc_onboarding_connection_later,
                R.string.rc_settings_title,R.string.rc_about_control})
            if(PhoneActivityPublicUi.findAction(activity,label)==view)out.put("action",activity.getString(label));
        return out;
    }
}
