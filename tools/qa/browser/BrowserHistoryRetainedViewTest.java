package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Application;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import dev.aicore.app.phone.browser.BrowserHistory;
import dev.aicore.app.phone.browser.PhoneBrowserView;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.reverb.ReverbBrowserChromeStartPage;

/** Single native-rendered retained-view regression using the existing actual Activity harness.
 * Public browser opening, framework focus/lifecycle and keyboard events; two real history owners
 * share fresh synthetic preferences. No private production invocation or field mutation.
 * Both arms must bind identical current BrowserHistory bytes; only presentation differs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, instrumentedPackages={"smallthingz.ui.animation.view"},
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserHistoryRetainedViewTest {
    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private PhoneBrowserView browser;
    private static final String DRAFT="unsubmitted address draft";
    private static final String OLD="Retired visit";
    private static final String NEW="Other owner visit";
    private static final String MERGED="Retained owner visit";

    public static void main(String[] args) {
        if(args.length!=0)throw new IllegalArgumentException("One exact retained-view method only");
        org.junit.runner.JUnitCore core=new org.junit.runner.JUnitCore();
        final int[] assumptions={0};
        core.addListener(new org.junit.runner.notification.RunListener(){
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure){assumptions[0]++;}
        });
        org.junit.runner.Result result=core.run(org.junit.runner.Request.method(BrowserHistoryRetainedViewTest.class,
            "retainedBlankHistoryRefreshesWithoutLosingEditorOrKeyboardRecovery"));
        for(org.junit.runner.notification.Failure failure:result.getFailures())System.err.println(failure.getTrace());
        System.out.println("RESULT run="+result.getRunCount()+" failures="+result.getFailureCount()+" ignored="+result.getIgnoreCount()+" assumptions="+assumptions[0]);
        System.exit(result.wasSuccessful()&&result.getRunCount()==1&&result.getIgnoreCount()==0&&assumptions[0]==0?0:1);
    }

    @After public void close() throws Exception {
        if(root!=null)try{root.verifyIsolation();}finally{root.close();}
    }

    @Test public void retainedBlankHistoryRefreshesWithoutLosingEditorOrKeyboardRecovery() throws Exception {
        root=new ActualPhoneActivityIsolation();
        activity=root.openHomeForPicker("LIGHT",1f,380,720);
        SharedPreferences preferences=activity.getSharedPreferences("phone_browser",0);
        assertFalse("Fresh history store",preferences.contains("recent_visits"));
        BrowserHistory retainedOwner=new BrowserHistory(preferences);
        BrowserHistory otherOwner=new BrowserHistory(preferences);
        retainedOwner.record("https://history.example/retired",OLD);
        click(PhoneActivityPublicUi.action(activity,R.string.rc_open_browser));
        browser=visibleBrowser();
        ReverbBrowserChromeStartPage initial=startPage();
        View retiredAction=action(OLD);
        browser.getAddressEditor().requestFocus();
        browser.getAddressEditor().setText(DRAFT);
        browser.getAddressEditor().setSelection(3,11);
        settle();
        assertEditor();
        snapshot("seeded");

        root.changeWindowFocus(activity,false);
        otherOwner.clear();
        root.changeWindowFocus(activity,true);
        settle();
        assertNull("Other-owner clear must retire the rendered old row",findAction(OLD));
        assertNull("Old start child detached",initial.getParent());
        assertTrue("Actual empty-history label",hasLabel(activity.getString(R.string.rc_browser_history_empty)));
        assertEditor();
        retiredAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null);
        settle();
        assertNoPage();
        snapshot("empty-editor-preserved");

        root.changeWindowFocus(activity,false);
        otherOwner.record("https://history.example/other",NEW);
        retainedOwner.record("https://history.example/retained",MERGED);
        root.changeWindowFocus(activity,true);
        settle();
        assertNotNull(action(NEW));assertNotNull(action(MERGED));assertNull(findAction(OLD));
        assertFalse("Merged history replaces empty state",hasLabel(activity.getString(R.string.rc_browser_history_empty)));
        assertEquals("Shared current model preserves both owners",2,retainedOwner.recent(80).size());
        assertEditor();
        ReverbBrowserChromeStartPage unchanged=startPage();
        root.changeWindowFocus(activity,false);root.changeWindowFocus(activity,true);settle();
        assertSame("Unchanged visible history does not replace the child",unchanged,startPage());
        assertEditor();

        View focusedOldRow=action(MERGED);
        HomeKeyboardFocusProbe keyboard=new HomeKeyboardFocusProbe(activity,root,new org.json.JSONArray(),"retained-history");
        boolean reachedOldRow=false;
        for(int i=0;i<16;i++){
            if(activity.getWindow().getDecorView().findFocus()==focusedOldRow){reachedOldRow=true;break;}
            keyboard.key(KeyEvent.KEYCODE_TAB,0);settle();
        }
        assertTrue("Ordinary Tab reaches recent row before removal",reachedOldRow);
        assertSame(focusedOldRow,activity.getWindow().getDecorView().findFocus());
        root.changeWindowFocus(activity,false);
        otherOwner.clear();
        root.changeWindowFocus(activity,true);settle();
        assertNull("Focused retired row is gone",findAction(MERGED));
        assertFalse("Retired focused row detached",focusedOldRow.isAttachedToWindow());
        assertEquals(DRAFT,browser.getAddressEditor().getText().toString());
        assertTrue(hasLabel(activity.getString(R.string.rc_browser_history_empty)));
        boolean reachedHistory=false;
        for(int i=0;i<16;i++){
            keyboard.key(KeyEvent.KEYCODE_TAB,0);settle();
            View focused=activity.getWindow().getDecorView().findFocus();
            assertNotNull("Keyboard traversal recovers after focused row removal",focused);
            assertTrue("New keyboard target attached and visible",focused.isAttachedToWindow()&&focused.isShown());
            assertNotSame(focusedOldRow,focused);
            android.graphics.Rect bounds=new android.graphics.Rect();
            assertTrue("Keyboard target has visible pixels",focused.getGlobalVisibleRect(bounds)&&!bounds.isEmpty());
            if(focused==action(activity.getString(R.string.rc_browser_history))){reachedHistory=true;break;}
        }
        assertTrue("Tab reaches the empty-page History action",reachedHistory);
        assertNoPage();
        snapshot("empty-keyboard-recovered");
        System.out.println("HISTORY_VIEW clear/merge/unchanged-child/editor-selection/focused-row-removal/native-render/Tab PASS");
    }

    private void assertEditor(){
        assertEquals(DRAFT,browser.getAddressEditor().getText().toString());
        assertEquals(3,browser.getAddressEditor().getSelectionStart());assertEquals(11,browser.getAddressEditor().getSelectionEnd());
        assertTrue("Address focus preserved across history refresh",browser.getAddressEditor().hasFocus());
        assertSame(browser.getAddressEditor(),activity.getWindow().getDecorView().findFocus());
    }
    private void assertNoPage() throws Exception {
        Field active=PhoneBrowserView.class.getDeclaredField("activeTab");active.setAccessible(true);
        Object tab=active.get(browser);Field page=tab.getClass().getDeclaredField("page");page.setAccessible(true);
        assertNull("No renderer/navigation from retired callback",page.get(tab));
    }
    private void click(View v)throws Exception{assertTrue(v.isShown());assertTrue(v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));settle();}
    private void settle()throws Exception{root.settleLayout(activity);root.advanceUiTime(activity,512);}
    private PhoneBrowserView visibleBrowser(){
        PhoneBrowserView found=null;
        for(View v:PhoneActivityPublicUi.views(PhoneActivityPublicUi.decor(activity)))if(v instanceof PhoneBrowserView&&v.isShown()&&v.isAttachedToWindow()){assertNull(found);found=(PhoneBrowserView)v;}
        assertNotNull(found);return found;
    }
    private ReverbBrowserChromeStartPage startPage(){
        ReverbBrowserChromeStartPage found=null;
        for(View v:PhoneActivityPublicUi.views(browser))if(v instanceof ReverbBrowserChromeStartPage&&v.isShown()&&v.isAttachedToWindow()){assertNull(found);found=(ReverbBrowserChromeStartPage)v;}
        assertNotNull(found);return found;
    }
    private View action(String label){View v=findAction(label);assertNotNull("Visible semantic action: "+label,v);return v;}
    private View findAction(String label){
        View found=null;
        for(View v:PhoneActivityPublicUi.views(browser)){
            if(!v.isShown()||!v.isAttachedToWindow())continue;
            AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();if(n==null)continue;
            try{if(v instanceof smallthingz.ui.components.NativeSettingsRow && label.contentEquals(((smallthingz.ui.components.NativeSettingsRow)v).getTitleView().getText()) && n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)){assertNull("Unique semantic action: "+label,found);found=v;}}finally{n.recycle();}
        }return found;
    }
    private boolean hasLabel(String label){
        for(View v:PhoneActivityPublicUi.views(browser)){
            if(!v.isShown()||!v.isAttachedToWindow())continue;
            AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();if(n==null)continue;
            try{if(labelled(n,label))return true;}finally{n.recycle();}
        }return false;
    }
    private static boolean labelled(AccessibilityNodeInfo n,String label){return label.contentEquals(n.getText()==null?"":n.getText())||label.contentEquals(n.getContentDescription()==null?"":n.getContentDescription());}
    private void snapshot(String name)throws Exception{
        View decor=activity.getWindow().getDecorView();Bitmap bitmap=Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);
        try{decor.draw(new Canvas(bitmap));try(OutputStream out=Files.newOutputStream(Path.of(System.getProperty("control.history.output"),name+".png"))){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));}}finally{bitmap.recycle();}
    }
}
