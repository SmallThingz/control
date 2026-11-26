import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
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

/** Actual shared Home controls, synthetic availability/callbacks; no PhoneActivity or device. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, instrumentedPackages={"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeNavigationRenderTest {
  @Test public void focusLightCompact() throws Exception { run(false,1f,true); }
  @Test public void focusDarkLargeText() throws Exception { run(true,2f,true); }
  @Test public void navigationLightCompact() throws Exception { run(false,1f,false); }
  @Test public void navigationDarkLargeText() throws Exception { run(true,2f,false); }
  private void run(boolean dark,float font,boolean focusOnly) throws Exception {
    Path out=Paths.get(System.getProperty("control.home.navigation.outputDir"));
    String id=(focusOnly?"focus":"navigation")+(dark?"-dark-font2":"-light-font1");
    JSONObject r=new JSONObject().put("id",id).put("status","started").put("wholePhoneActivity",false)
      .put("hardwareKeyboard",false).put("scope","Actual public shared Home controls; controlled target availability and callbacks")
      .put("artifacts",new JSONArray()).put("checks",new JSONArray());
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
      header=new ReverbProductTopBar(activity,theme,null); final ReverbProductTopBar h=header;
      Map<String,AtomicInteger> calls=new LinkedHashMap<>(); for(String key:new String[]{"Browser","About","Settings","Termux","Android","Shizuku","Root","Start","Dismiss"}) calls.put(key,new AtomicInteger());
      int icon=res(activity,"mipmap","ic_launcher"); String aboutLabel=activity.getString(res(activity,"string","rc_about_control"));
      ReverbProductIdentity identity=new ReverbProductIdentity.Launcher(icon,null,true);
      ReverbAboutDetails details=new ReverbAboutDetails(activity.getString(res(activity,"string","app_name")),"Version fixture", "Source code","ItsMeSamey/control","Fixture cannot open source",identity,aboutLabel);
      header.bind(theme,identity,aboutLabel,()->{calls.get("About").incrementAndGet();
        if(!focusOnly) assertTrue("Actual shared About opens",h.openAbout(theme,details,aboutLabel,()->false,()->{calls.get("Dismiss").incrementAndGet();return Unit.INSTANCE;},()->Unit.INSTANCE));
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
      if(focusOnly) {
        for(Map.Entry<String,View> entry:targets.entrySet()) {
          View view=entry.getValue(), other=view==primary?targets.get("Browser"):primary;
          assertTrue(other.requestFocus()); view.requestRectangleOnScreen(new Rect(0,0,view.getWidth(),view.getHeight()),true);settle();
          Bitmap before=draw(view);save(out,id+"-"+entry.getKey()+"-before.png",before,r);
          try {assertTrue(entry.getKey()+" focus accepted",view.requestFocus());settle();assertSame(view,decor.findFocus());
            Rect visible=new Rect();assertTrue(view.getGlobalVisibleRect(visible));assertTrue(visible.width()>0&&visible.height()>0);
            Bitmap after=draw(view);try {save(out,id+"-"+entry.getKey()+"-focused.png",after,r);
              int changed=changes(before,after);r.getJSONArray("checks").put(new JSONObject().put("action",entry.getKey()).put("focusPixelChanges",changed).put("visible",visible.toShortString()));
              assertTrue(entry.getKey()+" has a visible settled focus indication",changed>0);
            }finally{after.recycle();}
          }finally{before.recycle();}
        }
        saveView(out,id+"-home.png",decor,r);
      } else {
        View start=targets.get("Browser");assertTrue(start.requestFocus());settle();
        LinkedHashSet<View> visited=new LinkedHashSet<>();JSONArray order=new JSONArray();
        View current=start;
        for(int i=0;i<24;i++) {
          if(!visited.add(current)) break;
          String name=name(targets,current);order.put(name);assertTrue(current.isEnabled());assertTrue(current.isFocusable());
          if(!name.equals("About") && targets.containsValue(current)) {
            int count=calls.get(name).get();key(decor,KeyEvent.KEYCODE_DPAD_CENTER);assertEquals("One keyboard callback for "+name,count+1,calls.get(name).get());
          }
          View next=frame.focusSearch(current,View.FOCUS_FORWARD);assertNotNull("Forward focus route",next);
          assertTrue(next.requestFocus());settle();current=next;
        }
        r.put("frameworkForwardFocusOrder",order).put("traversalTransport","Android focusSearch/requestFocus; activation through actual DecorView key dispatch, not physical/system TAB delivery");
        assertTrue("All eight Home actions reachable by framework forward traversal",visited.containsAll(targets.values()));
        View about=targets.get("About");assertTrue(about.requestFocus());settle();key(decor,KeyEvent.KEYCODE_DPAD_CENTER);settle();
        Dialog dialog=ShadowDialog.getLatestDialog();assertNotNull(dialog);assertTrue(dialog.isShowing());assertTrue(dialog instanceof NativeFloatingDialog);
        View dialogDecor=dialog.getWindow().getDecorView();layout(dialogDecor,380,297);settle();saveView(out,id+"-about.png",dialogDecor,r);
        ((NativeFloatingDialog)dialog).requestDismiss();settle();
        assertFalse("Completed user dismiss closes dialog",dialog.isShowing());assertEquals(1,calls.get("Dismiss").get());assertSame("About trigger regains focus",about,decor.findFocus());
        saveView(out,id+"-about-return.png",decor,r);r.put("aboutOpened",true).put("aboutUserDismissed",true).put("aboutFocusReturned",true);
        // Disabled controls must leave the keyboard traversal/action set.
        widgets.bindToggle(toggles.get(0),false,false);settle();assertFalse(toggles.get(0).isFocusable());
        int before=calls.get("Termux").get();assertFalse(toggles.get(0).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));assertEquals(before,calls.get("Termux").get());
        widgets.bindToggle(toggles.get(0),false,true);settle();assertTrue(toggles.get(0).isFocusable());
        r.put("disabledActionRejectedAndRecovered",true);
      }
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
  static String name(Map<String,View> m,View v){for(Map.Entry<String,View> e:m.entrySet())if(e.getValue()==v)return e.getKey();return v.getClass().getName();}
  static void key(View root,int code){long t=SystemClock.uptimeMillis();assertTrue(root.dispatchKeyEvent(new KeyEvent(t,t,KeyEvent.ACTION_DOWN,code,0)));assertTrue(root.dispatchKeyEvent(new KeyEvent(t,t+1,KeyEvent.ACTION_UP,code,0)));settle();}
  static Bitmap draw(View v){assertTrue(v.getWidth()>0&&v.getHeight()>0);Bitmap b=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);v.draw(new Canvas(b));return b;}
  static int changes(Bitmap a,Bitmap b){assertEquals(a.getWidth(),b.getWidth());assertEquals(a.getHeight(),b.getHeight());int n=0;for(int y=0;y<a.getHeight();y++)for(int x=0;x<a.getWidth();x++)if(a.getPixel(x,y)!=b.getPixel(x,y))n++;return n;}
  static void saveView(Path out,String name,View v,JSONObject r)throws Exception{Bitmap b=draw(v);try{save(out,name,b,r);}finally{b.recycle();}}
  static void save(Path out,String name,Bitmap b,JSONObject r)throws Exception{Path p=out.resolve(name);try(OutputStream stream=Files.newOutputStream(p,StandardOpenOption.CREATE_NEW)){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,stream));}byte[] bytes=Files.readAllBytes(p);assertTrue(bytes.length<1024*1024);String sha=java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));r.getJSONArray("artifacts").put(new JSONObject().put("file",name).put("sha256",sha).put("bytes",bytes.length));}
}
