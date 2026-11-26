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
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.graphics.Insets;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.components.NativeFloatingDialog;
import smallthingz.ui.components.NativeGroupLayout;
import smallthingz.ui.components.NativeMaterialButtonView;
import smallthingz.ui.components.NativeTopBarInsets;
import smallthingz.ui.reverb.*;
import smallthingz.ui.scroll.NativeVerticalViewport;
import smallthingz.ui.text.view.ParagraphView;

/**
 * One new focused case: dark, font2, 380x297dp,160dpi. No prior navigation cases rerun.
 * Root compiles/runs using existing Q host classes/resource bootstrap, and sets
 * -Dcontrol.home.navigation.outputDir=<fresh output dir> (same property as navigation fixture).
 * Source only: no execution performed by the author. Actual shared About, public View tree,
 * NativeVerticalViewport and semantic nodes; no casts to private About classes/reflection.
 * Source contract: cb8 ReverbAboutContentView.kt repository callback false -> setLinkError;
 * NativeVerticalViewport public semantics scroll/rectangle request and saveScrollPosition.
 * Fixture labels/callback only, never a network/source-link request or whole PhoneActivity.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, instrumentedPackages={"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class AboutReachabilityRenderTest {
    private static final String REPOSITORY_TITLE="Source code";
    private static final String REPOSITORY_LABEL="ItsMeSamey/control";
    private static final String LINK_ERROR="Fixture cannot open source";

    @Test public void compactFont2RepositoryAndErrorReachable() throws Exception {
        String output=System.getProperty("control.home.navigation.outputDir");
        assertNotNull("Root supplies fresh output directory",output);
        Path out=Paths.get(output); Files.createDirectories(out);
        Path reportFile=out.resolve("about-reachability-dark-font2.json");
        assertFalse(reportFile.toString(),Files.exists(reportFile));
        JSONObject record=new JSONObject().put("status","started").put("viewportPx",new JSONArray(new int[]{380,297}))
                .put("densityDpi",160).put("fontScale",2).put("night",true)
                .put("wholePhoneActivity",false).put("deviceExecution",false).put("networkExecution",false)
                .put("physicalKeyboard",false).put("nativeSoftwareCanvas",true)
                .put("artifacts",new JSONArray()).put("scope","Actual shared About viewport, public semantics/keyboard callback; fixture link failure");
        String oldQualifiers=RuntimeEnvironment.getQualifiers();
        float oldFont=RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale;
        boolean oldPaused=ShadowChoreographer.isPaused(); Duration oldDelay=ShadowChoreographer.getFrameDelay();
        Boolean oldTouchMode=null;
        ActivityController<Activity> activityController=null;
        ReverbProductTopBar header=null;
        ReverbControlScreenFrame frame=null;
        NativeMaterialButtonView primary=null;
        AtomicInteger aboutCalls=new AtomicInteger(), repositoryCalls=new AtomicInteger(), dismissCalls=new AtomicInteger();
        try {
            ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            RuntimeEnvironment.setQualifiers("en-rUS-w380dp-h297dp-land-night-160dpi");
            RuntimeEnvironment.setFontScale(2f);
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
            activityController=Robolectric.buildActivity(Activity.class);
            Activity activity=activityController.get(); activity.setTheme(android.R.style.Theme_Material_NoActionBar);
            activityController.create().start().resume().visible();
            View decor=activity.getWindow().getDecorView(); oldTouchMode=decor.isInTouchMode();
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
            assertEquals(160,activity.getResources().getConfiguration().densityDpi);
            assertEquals(2f,activity.getResources().getConfiguration().fontScale,.001f);
            ReverbTheme theme=new ReverbEnvironment(activity,true).getTheme();
            ReverbControlScreenSections sections=new ReverbControlScreenSections(activity,new ReverbEnvironment(activity,true));
            header=new ReverbProductTopBar(activity,theme,null); final ReverbProductTopBar retainedHeader=header;
            String aboutLabel=activity.getString(resource(activity,"string","rc_about_control"));
            ReverbProductIdentity identity=new ReverbProductIdentity.Launcher(resource(activity,"mipmap","ic_launcher"),null,true);
            ReverbAboutDetails details=new ReverbAboutDetails(activity.getString(resource(activity,"string","app_name")),
                    "Version fixture",REPOSITORY_TITLE,REPOSITORY_LABEL,LINK_ERROR,identity,aboutLabel);
            header.bind(theme,identity,aboutLabel,()-> {
                aboutCalls.incrementAndGet();
                assertTrue("Actual shared About opens",retainedHeader.openAbout(theme,details,aboutLabel,
                        ()->{repositoryCalls.incrementAndGet();return false;},
                        ()->{dismissCalls.incrementAndGet();return Unit.INSTANCE;},()->Unit.INSTANCE));
                return Unit.INSTANCE;
            },new ReverbHeaderAction("Browser",()->Unit.INSTANCE,true,null),
                    new ReverbHeaderAction("Settings",()->Unit.INSTANCE,true,null),new NativeTopBarInsets(0,0,0),Collections.emptyList());
            primary=sections.action("Start",true,()->Unit.INSTANCE);
            frame=new ReverbControlScreenFrame(activity,theme,header,hidden(activity),
                    new ReverbBrowserChromeControlsScroll(activity,theme),hidden(activity),hidden(activity),primary);
            frame.getBrowserHost().setVisibility(View.GONE);frame.showPrimaryAction(true);frame.applySafeInsets(Insets.NONE);
            activity.setContentView(frame);layout(decor,380,297);layout(frame,380,297);
            settle();activityController.windowFocusChanged(true);settle();
            assertTrue(frame.isAttachedToWindow());assertTrue(frame.hasWindowFocus());assertFalse(frame.isInTouchMode());
            View trigger=describedAction(header,aboutLabel);
            assertTrue(trigger.requestFocus());settle();assertSame(trigger,decor.findFocus());
            key(decor,KeyEvent.KEYCODE_DPAD_CENTER);assertEquals(1,aboutCalls.get());
            Dialog dialog=ShadowDialog.getLatestDialog();assertNotNull(dialog);
            assertTrue(dialog instanceof NativeFloatingDialog);assertTrue(dialog.isShowing());
            View dialogDecor=dialog.getWindow().getDecorView();layout(dialogDecor,380,297);settle();
            assertEquals(380,dialogDecor.getWidth());assertEquals(297,dialogDecor.getHeight());
            NativeVerticalViewport viewport=onlyViewport(dialogDecor);
            assertTrue(viewport.isAttachedToWindow());
            ParagraphView title=paragraph(dialogDecor,REPOSITORY_TITLE);
            ParagraphView repositoryLabel=paragraph(dialogDecor,REPOSITORY_LABEL);
            View repository=clickableAncestor(title,viewport);
            View repositoryCard=groupCardAncestor(repository,viewport);
            int initialScroll=viewport.saveScrollPosition();
            record.put("initialScroll",initialScroll).put("repositoryInitiallyFullyVisible",fullyVisible(repositoryCard,viewport,dialogDecor));
            capture(out,"about-reachability-initial.png",dialogDecor,record);
            assertFalse("Reproduce compact font2 overflow; no viewport enlargement",fullyVisible(repositoryCard,viewport,dialogDecor));
            assertTrue("Actual About viewport can scroll forward",viewport.canScrollVertically(1));
            AccessibilityNodeInfo scrollNode=viewport.createAccessibilityNodeInfo();assertNotNull(scrollNode);
            try {
                assertTrue(scrollNode.isScrollable());
                assertTrue(scrollNode.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD));
            } finally {scrollNode.recycle();}
            assertTrue("Public semantics scroll admitted",viewport.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
            settle();
            int afterSemanticScroll=viewport.saveScrollPosition();
            assertTrue("Semantics scroll actually moves the custom viewport",afterSemanticScroll>initialScroll);
            reveal(repositoryCard,viewport,dialogDecor);
            assertFullyVisible("Repository card",repositoryCard,viewport,dialogDecor);
            assertFullyVisible("Repository title",title,viewport,dialogDecor);
            assertFullyVisible("Repository label",repositoryLabel,viewport,dialogDecor);
            JSONObject repositorySemantics=semanticText(title,REPOSITORY_TITLE);
            JSONObject labelSemantics=semanticText(repositoryLabel,REPOSITORY_LABEL);
            AccessibilityNodeInfo repositoryNode=repository.createAccessibilityNodeInfo();assertNotNull(repositoryNode);
            try {
                assertTrue(repositoryNode.isEnabled());assertTrue(repositoryNode.isFocusable());assertTrue(repositoryNode.isClickable());
                assertTrue(repositoryNode.isVisibleToUser());
                assertTrue(repositoryNode.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
            } finally {repositoryNode.recycle();}
            assertTrue(repository.requestFocus());settle();assertSame(repository,dialogDecor.findFocus());
            assertFullyVisible("Focused repository",repositoryCard,viewport,dialogDecor);
            record.put("afterSemanticScroll",afterSemanticScroll).put("repositoryScroll",viewport.saveScrollPosition())
                    .put("repositoryBounds",screenBounds(repositoryCard).toShortString())
                    .put("repositoryTitleSemantics",repositorySemantics).put("repositoryLabelSemantics",labelSemantics);
            capture(out,"about-reachability-repository.png",dialogDecor,record);
            assertEquals(0,repositoryCalls.get());
            // Real modal key dispatch; direct invokeSourceClick/private reflection is never used.
            key(dialogDecor,KeyEvent.KEYCODE_DPAD_CENTER);assertEquals("Exactly one failed source-open callback",1,repositoryCalls.get());
            layout(dialogDecor,380,297);settle();
            assertTrue(dialog.isShowing());
            ParagraphView errorText=paragraph(dialogDecor,LINK_ERROR);
            View errorCard=groupCardAncestor(errorText,viewport);
            assertEquals(View.VISIBLE,errorCard.getVisibility());
            int errorBefore=viewport.saveScrollPosition();
            reveal(errorCard,viewport,dialogDecor);
            assertFullyVisible("Actual error card",errorCard,viewport,dialogDecor);
            assertFullyVisible("Complete error text",errorText,viewport,dialogDecor);
            JSONObject errorSemantics=semanticText(errorText,LINK_ERROR);
            record.put("errorScrollBeforeReveal",errorBefore).put("errorScrollAfterReveal",viewport.saveScrollPosition())
                    .put("errorBounds",screenBounds(errorCard).toShortString()).put("errorSemantics",errorSemantics)
                    .put("repositoryCallbackCount",repositoryCalls.get()).put("repositoryCallbackReturned",false)
                    .put("errorRenderedAndFullyReachable",true);
            capture(out,"about-reachability-error.png",dialogDecor,record);
            // Explicitly a public dismissal-path check, not physical Back/Escape gesture coverage.
            ((NativeFloatingDialog)dialog).requestDismiss();settle();
            assertFalse(dialog.isShowing());assertEquals(1,dismissCalls.get());
            assertSame("About trigger regains framework focus",trigger,decor.findFocus());
            record.put("publicDismissalCompleted",true).put("dismissCallbackCount",dismissCalls.get()).put("triggerFocusReturned",true);
            capture(out,"about-reachability-return.png",decor,record);
            record.put("status","assertions_passed").put("limits","One dark compact font2 host fixture; public semantics scroll, "
                    +"rectangle reveal, DecorView key activation, public dismissal path. No network, actual repository launch, "
                    +"physical keyboard, system TAB/Back/gesture, TalkBack service, PhoneActivity or device/GPU qualification.");
        } catch(Exception|AssertionError failure) {
            record.put("status","failed").put("failure",failure.toString());throw failure;
        } finally {
            try {
                try {if(header!=null)header.closeAbout();}
                finally {
                    try {if(frame!=null)frame.cancelTransition();}
                    finally {try {if(primary!=null)primary.close();} finally {if(activityController!=null)activityController.pause().stop().destroy();}}
                }
                record.put("fixtureCleanupCompleted",true);
            } finally {
                try {
                    if(oldTouchMode!=null)androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(oldTouchMode);
                    ShadowChoreographer.setPaused(oldPaused);ShadowChoreographer.setFrameDelay(oldDelay);
                    RuntimeEnvironment.setQualifiers(oldQualifiers);RuntimeEnvironment.setFontScale(oldFont);
                } finally {Files.writeString(reportFile,record.toString(2)+"\n",StandardOpenOption.CREATE_NEW);}
            }
        }
    }

    // Reveal uses public child rectangle routing and a bounded virtual-frame drain, never state setters.
    private static void reveal(View child,NativeVerticalViewport viewport,View decor) {
        for(int attempt=0;attempt<3&&!fullyVisible(child,viewport,decor);attempt++) {
            child.requestRectangleOnScreen(new Rect(0,0,child.getWidth(),child.getHeight()),true);settle();
        }
        assertFullyVisible("Requested descendant",child,viewport,decor);
    }
    private static Rect screenBounds(View view) {
        int[] xy=new int[2];view.getLocationOnScreen(xy);return new Rect(xy[0],xy[1],xy[0]+view.getWidth(),xy[1]+view.getHeight());
    }
    private static Rect clip(NativeVerticalViewport viewport,View decor) {
        Rect result=new Rect();viewport.semanticsViewport(result);
        int[] xy=new int[2];viewport.getLocationOnScreen(xy);result.offset(xy[0],xy[1]);
        Rect visible=new Rect();assertTrue(viewport.getGlobalVisibleRect(visible));
        assertTrue(result.intersect(visible));assertTrue(result.intersect(screenBounds(decor)));return result;
    }
    private static boolean fullyVisible(View child,NativeVerticalViewport viewport,View decor) {
        Rect actual=new Rect();return child.isShown()&&child.getWidth()>0&&child.getHeight()>0
                &&child.getGlobalVisibleRect(actual)&&actual.equals(screenBounds(child))&&clip(viewport,decor).contains(screenBounds(child));
    }
    private static void assertFullyVisible(String label,View child,NativeVerticalViewport viewport,View decor) {
        assertTrue(label+" fully inside actual viewport: child="+screenBounds(child)+", clip="+clip(viewport,decor),fullyVisible(child,viewport,decor));
    }
    private static List<View> views(View root) {
        List<View> out=new ArrayList<>();out.add(root);
        if(root instanceof ViewGroup){ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++)out.addAll(views(group.getChildAt(i)));}return out;
    }
    private static NativeVerticalViewport onlyViewport(View root) {
        List<NativeVerticalViewport> found=new ArrayList<>();for(View v:views(root))if(v instanceof NativeVerticalViewport)found.add((NativeVerticalViewport)v);
        assertEquals("One actual About viewport",1,found.size());return found.get(0);
    }
    private static ParagraphView paragraph(View root,String text) {
        List<ParagraphView> found=new ArrayList<>();for(View v:views(root))if(v instanceof ParagraphView&&text.equals(((ParagraphView)v).getText()))found.add((ParagraphView)v);
        assertEquals("One actual paragraph for "+text,1,found.size());return found.get(0);
    }
    private static View clickableAncestor(View child,NativeVerticalViewport stop) {
        for(ViewParent p=child.getParent();p instanceof View&&p!=stop;p=p.getParent()) {
            View v=(View)p;if(v.isClickable()&&v.isFocusable())return v;
        }
        throw new AssertionError("No public clickable repository ancestor");
    }
    private static View groupCardAncestor(View child,NativeVerticalViewport stop) {
        for(ViewParent p=child.getParent();p instanceof View&&p!=stop;p=p.getParent()) {
            if(p instanceof NativeGroupLayout){assertTrue(p.getParent() instanceof View);return (View)p.getParent();}
        }
        throw new AssertionError("No public NativeGroupLayout card ancestor");
    }
    private static JSONObject semanticText(ParagraphView view,String expected) throws Exception {
        AccessibilityNodeInfo n=view.createAccessibilityNodeInfo();assertNotNull(n);
        try {assertTrue("Text exposed in actual dialog semantics",n.isVisibleToUser());assertEquals(expected,String.valueOf(n.getText()));
            Rect b=new Rect();n.getBoundsInScreen(b);assertFalse(b.isEmpty());
            return new JSONObject().put("text",String.valueOf(n.getText())).put("visible",n.isVisibleToUser()).put("bounds",b.toShortString());
        } finally {n.recycle();}
    }
    private static View describedAction(View root,String label) {
        List<View> found=new ArrayList<>();for(View v:views(root)) {
            AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();if(n==null)continue;
            try{if(n.isClickable()&&label.equals(String.valueOf(n.getContentDescription())))found.add(v);}finally{n.recycle();}
        }
        assertEquals("About trigger",1,found.size());return found.get(0);
    }
    private static View hidden(Activity a){View v=new View(a);v.setVisibility(View.GONE);return v;}
    private static int resource(Activity a,String type,String name){int id=a.getResources().getIdentifier(name,type,"app.smallthingz.control");assertTrue(name,id!=0);return id;}
    private static void layout(View v,int w,int h){v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);}
    private static void settle(){for(int i=0;i<32;i++)ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16));}
    private static void key(View root,int code){long t=SystemClock.uptimeMillis();assertTrue(root.dispatchKeyEvent(new KeyEvent(t,t,KeyEvent.ACTION_DOWN,code,0)));assertTrue(root.dispatchKeyEvent(new KeyEvent(t,t+1,KeyEvent.ACTION_UP,code,0)));settle();}
    private static void capture(Path out,String name,View view,JSONObject record)throws Exception {
        assertTrue(view.getWidth()>0&&view.getHeight()>0);Bitmap bitmap=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        Path p=out.resolve(name);
        try {Canvas canvas=new Canvas(bitmap);assertFalse(canvas.isHardwareAccelerated());view.draw(canvas);
            try(OutputStream stream=Files.newOutputStream(p,StandardOpenOption.CREATE_NEW)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}
        } finally {bitmap.recycle();}
        byte[] bytes=Files.readAllBytes(p);record.getJSONArray("artifacts").put(new JSONObject().put("file",name).put("bytes",bytes.length)
                .put("sha256",java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))));
    }
}
