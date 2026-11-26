import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.graphics.Insets;
import java.nio.file.*;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Unit;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import smallthingz.ui.components.*;
import smallthingz.ui.reverb.*;

/**
 * Focus-only successor of navigation-run-02. Exactly two cases: compact light/font1 and dark/font2.
 * Root reuses Q resource bootstrap/current host classes and control.home.navigation.outputDir.
 * No prior navigation/About cases, no source-link invocation, no palette changes or private reflection.
 * For each of eight actual public actions: off baseline/control, focus-on/control, off/on reversal.
 * All waits are bounded 256ms virtual frame drains; no real sleeps or unbounded idling.
 * A failed stability assertion is evidence, not permission to ignore changing pixels.
 * Source-only preparation: root owns compile/run. Full-window captures accompany local pairs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, instrumentedPackages={"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeFocusStabilityRenderTest {
  @Test public void stableFocusLightCompact() throws Exception { run(false,1f); }
  @Test public void stableFocusDarkLargeText() throws Exception { run(true,2f); }
  private void run(boolean dark,float font) throws Exception {
    Path out=Paths.get(System.getProperty("control.home.navigation.outputDir"));
    String id="focus-stability"+(dark?"-dark-font2":"-light-font1");
    JSONObject r=new JSONObject().put("id",id).put("status","started").put("wholePhoneActivity",false)
      .put("hardwareKeyboard",false).put("scope","Actual public shared Home controls; controlled target availability and callbacks")
      .put("artifacts",new JSONArray()).put("checks",new JSONArray())
      .put("unchangedFocusControlMs",256).put("counterfactualOffOn",true).put("wholeWindowCaptures",true);
    String old=RuntimeEnvironment.getQualifiers(); float oldFont=RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale;
    boolean paused=ShadowChoreographer.isPaused(); Duration delay=ShadowChoreographer.getFrameDelay();
    ActivityController<Activity> ac=null; ReverbProductTopBar header=null; ReverbControlScreenFrame frame=null;
    NativeMaterialButtonView primary=null; List<NativeToggleRow> toggles=new ArrayList<>();
    try {
      ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
      RuntimeEnvironment.setQualifiers("en-rUS-w380dp-h297dp-land-"+(dark?"night":"notnight")+"-160dpi");
      RuntimeEnvironment.setFontScale(font);
      androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
      ac=Robolectric.buildActivity(Activity.class); Activity activity=ac.get();
      activity.setTheme(dark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
      ac.create().start().resume().visible();
      ReverbEnvironment environment=new ReverbEnvironment(activity,dark); ReverbTheme theme=environment.getTheme();
      ReverbApplicationWidgets widgets=new ReverbApplicationWidgets(activity,theme);
      ReverbControlScreenSections sections=new ReverbControlScreenSections(activity,environment);
      header=new ReverbProductTopBar(activity,theme,null);
      Map<String,AtomicInteger> calls=new LinkedHashMap<>(); for(String key:new String[]{"Browser","About","Settings","Termux","Android","Shizuku","Root","Start","Dismiss"}) calls.put(key,new AtomicInteger());
      int icon=res(activity,"mipmap","ic_launcher"); String aboutLabel=activity.getString(res(activity,"string","rc_about_control"));
      ReverbProductIdentity identity=new ReverbProductIdentity.Launcher(icon,null,true);
      header.bind(theme,identity,aboutLabel,()->{calls.get("About").incrementAndGet();
        return Unit.INSTANCE;},new ReverbHeaderAction("Browser",()->{calls.get("Browser").incrementAndGet();return Unit.INSTANCE;},true,null),
        new ReverbHeaderAction("Settings",()->{calls.get("Settings").incrementAndGet();return Unit.INSTANCE;},true,null),new NativeTopBarInsets(0,0,0),Collections.emptyList());
      primary=sections.action("Start",true,()->{calls.get("Start").incrementAndGet();return Unit.INSTANCE;});
      ReverbBrowserChromeControlsScroll scroll=new ReverbBrowserChromeControlsScroll(activity,theme);
      frame=new ReverbControlScreenFrame(activity,theme,header,hidden(activity),scroll,hidden(activity),hidden(activity),primary);
      frame.getBrowserHost().setVisibility(View.GONE); frame.showPrimaryAction(true); frame.applySafeInsets(Insets.NONE);
      for(String label:new String[]{"Termux","Android","Shizuku","Root"}) {
        NativeToggleRow row=widgets.toggle(label,checked->{calls.get(label).incrementAndGet();return Unit.INSTANCE;});
        widgets.bindToggle(row,false,true);toggles.add(row);
      }
      frame.getControlsContent().addView(sections.targets(new ArrayList<View>(toggles)));
      activity.setContentView(frame); View decor=activity.getWindow().getDecorView(); layout(decor,380,297);layout(frame,380,297);settle();ac.windowFocusChanged(true);settle();
      assertTrue(frame.isAttachedToWindow()); assertTrue(frame.hasWindowFocus());assertFalse(frame.isInTouchMode());
      LinkedHashMap<String,View> targets=new LinkedHashMap<>();targets.put("Browser",action(header,"Browser"));targets.put("About",action(header,aboutLabel));targets.put("Settings",action(header,"Settings"));
      for(int i=0;i<toggles.size();i++) targets.put(new String[]{"Termux","Android","Shizuku","Root"}[i],toggles.get(i));targets.put("Start",primary);
      r.put("viewport",new JSONArray(new int[]{380,297})).put("fontScale",font).put("actionCount",targets.size());
      for(Map.Entry<String,View> entry:targets.entrySet()) {
        View view=entry.getValue(); view.requestRectangleOnScreen(new Rect(0,0,view.getWidth(),view.getHeight()),true);settle(); AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();assertNotNull(entry.getKey()+" semantic node",node);
        try { assertTrue(node.isEnabled());assertTrue(node.isFocusable());assertTrue(node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)); }
        finally {node.recycle();}
      }
      for(Map.Entry<String,View> entry:targets.entrySet()) {
        String actionName=entry.getKey();View view=entry.getValue(), other=view==primary?targets.get("Browser"):primary;
        JSONObject check=new JSONObject().put("action",actionName).put("status","started");
        r.getJSONArray("checks").put(check);
        Bitmap baseline=null, baselineControl=null, focused=null, focusedControl=null, offAgain=null, onAgain=null;
        try {
          assertTrue("Control focus accepted",other.requestFocus());
          view.requestRectangleOnScreen(new Rect(0,0,view.getWidth(),view.getHeight()),true);settle();
          assertSame("Off baseline target must not own framework focus",other,decor.findFocus());assertFalse(view.hasFocus());
          Rect beforeVisible=localVisible(view);
          baseline=draw(view);save(out,id+"-"+actionName+"-off.png",baseline,r);
          settle(); // Extra 256ms with exactly the same focus and no intervening action.
          assertSame(other,decor.findFocus());assertFalse(view.hasFocus());
          baselineControl=draw(view);save(out,id+"-"+actionName+"-off-control.png",baselineControl,r);
          int unchangedOff=changes(baseline,baselineControl);
          check.put("offUnchangedFocusPixelChanges",unchangedOff);
          assertEquals(actionName+" unchanged off-focus control must be pixel-identical",0,unchangedOff);

          assertTrue(actionName+" focus accepted",view.requestFocus());settle();assertSame(view,decor.findFocus());
          Rect focusedVisible=localVisible(view), visibleIntersection=new Rect(beforeVisible);
          assertTrue("Comparable visible region",visibleIntersection.intersect(focusedVisible));
          focused=draw(view);save(out,id+"-"+actionName+"-on.png",focused,r);
          int changed=changes(baselineControl,focused);
          int visibleChanged=visibleChanges(baselineControl,focused,visibleIntersection);
          check.put("focusOnPixelChanges",changed).put("visibleFocusOnPixelChanges",visibleChanged)
            .put("comparedVisibleLocalRect",visibleIntersection.toShortString());
          assertTrue(actionName+" focus changes pixels inside actually visible region",visibleChanged>0);
          settle(); // Another 256ms with focus unchanged.
          assertSame(view,decor.findFocus());focusedControl=draw(view);
          save(out,id+"-"+actionName+"-on-control.png",focusedControl,r);
          int unchangedOn=changes(focused,focusedControl);
          check.put("onUnchangedFocusPixelChanges",unchangedOn);
          assertEquals(actionName+" unchanged on-focus control must be pixel-identical",0,unchangedOn);
          Rect global=new Rect();assertTrue(view.getGlobalVisibleRect(global));
          check.put("focusedGlobalVisibleRect",global.toShortString());
          saveView(out,id+"-"+actionName+"-focused-window.png",decor,r);

          // Reversible counterfactual: same public focus API, no color/palette/indication setters.
          assertTrue(other.requestFocus());
          view.requestRectangleOnScreen(new Rect(0,0,view.getWidth(),view.getHeight()),true);settle();
          assertSame(other,decor.findFocus());assertFalse(view.hasFocus());
          offAgain=draw(view);int offReturn=changes(baselineControl,offAgain);
          check.put("offReturnVsStableBaselinePixelChanges",offReturn);
          assertEquals(actionName+" removing focus restores stable baseline",0,offReturn);
          assertTrue(view.requestFocus());settle();assertSame(view,decor.findFocus());
          onAgain=draw(view);int onReturn=changes(focusedControl,onAgain);
          check.put("onReturnVsStableFocusedPixelChanges",onReturn);
          assertEquals(actionName+" restoring focus reproduces stable focused pixels",0,onReturn);
          check.put("status","assertions_passed");
        } finally {
          for(Bitmap bitmap:new Bitmap[]{baseline,baselineControl,focused,focusedControl,offAgain,onAgain})if(bitmap!=null)bitmap.recycle();
        }
      }
      for(Map.Entry<String,AtomicInteger> callback:calls.entrySet())assertEquals("Focus never activates fixture callback: "+callback.getKey(),0,callback.getValue().get());
      r.put("fixtureCallbacksInvoked",false).put("limits","Public programmatic focus transitions in native software host rendering. "
        +"Pixel stability and reversible visual difference do not measure contrast/readability or prove keyboard traversal, "
        +"real hardware/device focus, TalkBack, pointer-input delivery, GPU/PixelCopy or complete PhoneActivity behavior.");
      r.put("status","assertions_passed");
    } catch(Exception|AssertionError e) {r.put("status","failed").put("error",e.toString());throw e;}
    finally {
      Files.writeString(out.resolve(id+".json"),r.toString(2)+"\n",StandardOpenOption.CREATE_NEW);
      if(header!=null)header.closeAbout();if(frame!=null)frame.cancelTransition();for(NativeToggleRow t:toggles)t.close();if(primary!=null)primary.close();
      if(ac!=null)ac.pause().stop().destroy();ShadowChoreographer.setPaused(paused);ShadowChoreographer.setFrameDelay(delay);RuntimeEnvironment.setQualifiers(old);RuntimeEnvironment.setFontScale(oldFont);
    }
  }
  static int res(Activity a,String type,String name){int id=a.getResources().getIdentifier(name,type,"app.smallthingz.control");assertTrue(name,id!=0);return id;}
  static View hidden(Activity a){View v=new View(a);v.setVisibility(View.GONE);return v;}
  static void layout(View v,int w,int h){v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);}
  static void settle(){for(int i=0;i<16;i++)ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16));}
  static View action(View root,String label){ArrayList<View> found=new ArrayList<>();walk(root,found,label);assertEquals(label,1,found.size());return found.get(0);}
  static void walk(View v,List<View> found,String label){if(v.getVisibility()!=View.VISIBLE)return;AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();if(n!=null){try{if(n.isClickable()&&label.equals(String.valueOf(n.getContentDescription())))found.add(v);}finally{n.recycle();}}if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)walk(g.getChildAt(i),found,label);}}
  static Bitmap draw(View v){assertTrue(v.getWidth()>0&&v.getHeight()>0);Bitmap b=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);v.draw(new Canvas(b));return b;}
  static Rect localVisible(View view){Rect rect=new Rect();assertTrue("Target has a visible local region",view.getLocalVisibleRect(rect));assertTrue(rect.width()>0&&rect.height()>0);return rect;}
  static int visibleChanges(Bitmap a,Bitmap b,Rect visible){assertEquals(a.getWidth(),b.getWidth());assertEquals(a.getHeight(),b.getHeight());Rect area=new Rect(visible);assertTrue(area.intersect(0,0,a.getWidth(),a.getHeight()));int changed=0;for(int y=area.top;y<area.bottom;y++)for(int x=area.left;x<area.right;x++)if(a.getPixel(x,y)!=b.getPixel(x,y))changed++;return changed;}
  static int changes(Bitmap a,Bitmap b){assertEquals(a.getWidth(),b.getWidth());assertEquals(a.getHeight(),b.getHeight());int n=0;for(int y=0;y<a.getHeight();y++)for(int x=0;x<a.getWidth();x++)if(a.getPixel(x,y)!=b.getPixel(x,y))n++;return n;}
  static void saveView(Path out,String name,View v,JSONObject r)throws Exception{Bitmap b=draw(v);try{save(out,name,b,r);}finally{b.recycle();}}
  static void save(Path out,String name,Bitmap b,JSONObject r)throws Exception{Path p=out.resolve(name);try(OutputStream stream=Files.newOutputStream(p,StandardOpenOption.CREATE_NEW)){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,stream));}byte[] bytes=Files.readAllBytes(p);assertTrue(bytes.length<1024*1024);String sha=java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));r.getJSONArray("artifacts").put(new JSONObject().put("file",name).put("sha256",sha).put("bytes",bytes.length));}
}
