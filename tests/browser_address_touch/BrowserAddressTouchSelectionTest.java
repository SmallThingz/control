import static org.junit.Assert.*;
import android.app.Application;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.RunWith;
import org.junit.internal.TextListener;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.components.NativeTextField;

/** Optional Control integration child of qualified Browser05 + BrowserPill source03.
 * One native input case, fresh actual Control fixture per LTR/RTL direction.
 * No editor focus/selection setters or product callbacks implement the tested actions.
 * Existing Browser05 read helper observes only the navigation counter.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="mdpi", application=Application.class,
    instrumentedPackages={"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserAddressTouchSelectionTest {
    public static final String METHOD="firstTapSelectsAllThenLaterTapPlacesCursor";
    public static void main(String[] args) {
        if(args.length!=1 || !METHOD.equals(args[0])) throw new IllegalArgumentException("One exact touch-selection case required");
        JUnitCore core=new JUnitCore();core.addListener(new TextListener(System.out));
        Result r=core.run(Request.method(BrowserAddressTouchSelectionTest.class,METHOD));
        System.exit(r.wasSuccessful()?0:1);
    }
    @Test public void firstTapSelectsAllThenLaterTapPlacesCursor() throws Exception {
        BrowserPillRegressionTest.admitted();
        JSONArray observations=new JSONArray();boolean passed=false;
        try {
            for(int direction:new int[]{View.LAYOUT_DIRECTION_LTR,View.LAYOUT_DIRECTION_RTL}) {
                new Instrumentation().setInTouchMode(true); // Default before the fresh window exists.
                try(PhoneBrowserSnapshotTest.Fixture f=new PhoneBrowserSnapshotTest.Fixture()) {
                    assertTrue("Leave the fixture overview through its actual route",f.browser.goBack());
                    PhoneBrowserSnapshotTest.settle();f.browser.setLayoutDirection(direction);
                    BrowserPillRegressionTest.size(f.browser,380,480);PhoneBrowserSnapshotTest.settle();
                    BrowserPillRegressionTest.size(f.browser,380,480);
                    NativeTextField editor=f.browser.getAddressEditor();
                    assertTrue(editor.isAttachedToWindow()&&editor.isShown()&&editor.hasWindowFocus());
                    assertFalse("First tap must start from an unfocused editor",editor.hasFocus());
                    Editable text=editor.getText();String committed=text.toString();
                    assertEquals(PhoneBrowserSnapshotTest.URL,committed);
                    int inputType=editor.getInputType(),imeOptions=editor.getImeOptions();
                    assertEquals(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,inputType);
                    long navigation=operation(f);
                    float firstX=editor.getCompoundPaddingLeft()+
                        (editor.getWidth()-editor.getCompoundPaddingLeft()-editor.getCompoundPaddingRight())/2f;
                    float y=editor.getHeight()/2f;
                    JSONObject row=new JSONObject().put("direction",direction).put("width",380)
                        .put("initialText",committed).put("firstTapX",firstX).put("tapY",y);
                    observations.put(row);
                    tap(f.activity.getWindow().getDecorView(),editor,firstX,y);
                    row.put("firstSelectionStart",editor.getSelectionStart()).put("firstSelectionEnd",editor.getSelectionEnd());
                    BrowserPillRegressionTest.save(f.browser.getChromeToolbar(),"touch-select-all-"+direction);
                    assertTrue(editor.isInTouchMode());assertTrue("Actual finger tap gains editor focus",editor.hasFocus());
                    assertEquals(0,Math.min(editor.getSelectionStart(),editor.getSelectionEnd()));
                    assertEquals("First tap selects the entire URL",committed.length(),Math.max(editor.getSelectionStart(),editor.getSelectionEnd()));
                    assertSame(text,editor.getText());assertEquals(committed,text.toString());assertEquals(navigation,operation(f));
                    // A second independent tap, never an accidental platform double-tap.
                    ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(ViewConfiguration.getDoubleTapTimeout()+1L));
                    Layout layout=editor.getLayout();assertNotNull(layout);
                    int offset=-1;float cursorX=Float.NaN;
                    for(int candidate=1;candidate<committed.length()-1;candidate++) {
                        int line=layout.getLineForOffset(candidate);assertEquals("Single-line actual address",0,line);
                        float x=layout.getPrimaryHorizontal(candidate)+editor.getTotalPaddingLeft()-editor.getScrollX();
                        if(x<=editor.getCompoundPaddingLeft()+8 || x>=editor.getWidth()-editor.getCompoundPaddingRight()-8)continue;
                        if(editor.getOffsetForPosition(x,y)==candidate){offset=candidate;cursorX=x;break;}
                    }
                    assertTrue("A real visible interior glyph boundary is required",offset>0&&offset<committed.length());
                    int expectedOffset=editor.getOffsetForPosition(cursorX,y);
                    assertEquals(offset,expectedOffset);
                    row.put("secondTapX",cursorX).put("scrollBeforeSecondTap",editor.getScrollX()).put("expectedCursor",expectedOffset);
                    tap(f.activity.getWindow().getDecorView(),editor,cursorX,y);
                    row.put("cursorStart",editor.getSelectionStart()).put("cursorEnd",editor.getSelectionEnd());
                    BrowserPillRegressionTest.save(f.browser.getChromeToolbar(),"touch-cursor-"+direction);
                    assertTrue(editor.hasFocus());assertTrue(editor.isInTouchMode());
                    assertEquals("Later tap collapses selection at the native hit-test offset",expectedOffset,editor.getSelectionStart());
                    assertEquals(expectedOffset,editor.getSelectionEnd());assertEquals(committed,text.toString());
                    assertSame(text,editor.getText());assertEquals(inputType,editor.getInputType());assertEquals(imeOptions,editor.getImeOptions());
                    assertEquals(navigation,operation(f));
                    EditorInfo info=new EditorInfo();InputConnection input=editor.onCreateInputConnection(info);assertNotNull(input);
                    String sentinel="Z";
                    String expected=committed.substring(0,expectedOffset)+sentinel+committed.substring(expectedOffset);
                    try {
                        assertEquals(inputType|InputType.TYPE_TEXT_VARIATION_URI,info.inputType);
                        assertEquals(expectedOffset,editor.getSelectionStart());assertEquals(expectedOffset,editor.getSelectionEnd());
                        assertTrue("Native InputConnection inserts at the finger-selected cursor",input.commitText(sentinel,1));
                    } finally {input.closeConnection();}
                    PhoneBrowserSnapshotTest.settle();
                    row.put("insertedText",editor.getText().toString()).put("insertedSelectionStart",editor.getSelectionStart())
                        .put("insertedSelectionEnd",editor.getSelectionEnd());
                    BrowserPillRegressionTest.save(f.browser.getChromeToolbar(),"touch-inserted-"+direction);
                    assertSame(text,editor.getText());assertEquals(expected,text.toString());
                    assertEquals(expectedOffset+1,editor.getSelectionStart());assertEquals(expectedOffset+1,editor.getSelectionEnd());
                    assertTrue(editor.hasFocus());assertEquals(inputType,editor.getInputType());assertEquals(imeOptions,editor.getImeOptions());
                    assertEquals("Touch/editing never submits navigation",navigation,operation(f));
                    assertEquals("Existing ShadowWebView retains its committed URL",committed,f.web.getUrl());
                    row.put("passed",true);
                }
            }
            passed=true;
        } finally {
            Files.writeString(Path.of(System.getProperty("address.test.output"),"address-touch-selection.json"),
                new JSONObject().put("status",passed?"PASS":"FAIL").put("observations",observations)
                    .put("actualControlBrowser",true).put("frameworkNativeInput",true)
                    .put("physicalImeQualified",false).put("networkQualified",false).put("phoneQualified",false)
                    .toString(2)+"\n",StandardOpenOption.CREATE_NEW);
        }
    }
    static long operation(PhoneBrowserSnapshotTest.Fixture f) throws Exception {
        return ((Number)PhoneBrowserSnapshotTest.read(f.browser,"nextLoadingOperation")).longValue();
    }
    static void tap(View decor,NativeTextField editor,float localX,float localY) {
        assertTrue("Finger stays outside the site target",localX>editor.getCompoundPaddingLeft() &&
            localX<editor.getWidth()-editor.getCompoundPaddingRight());
        assertTrue(localY>0&&localY<editor.getHeight());
        Object root=BrowserPillRegressionTest.frameworkRoot(decor);int[] at=new int[2];editor.getLocationInWindow(at);
        long down=SystemClock.uptimeMillis();
        for(int phase:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}) {
            MotionEvent.PointerProperties p=new MotionEvent.PointerProperties();p.id=0;p.toolType=MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerCoords c=new MotionEvent.PointerCoords();c.x=at[0]+localX;c.y=at[1]+localY;c.pressure=1;c.size=1;
            BrowserPillRegressionTest.deliverFramework(root,MotionEvent.obtain(down,SystemClock.uptimeMillis(),phase,1,
                new MotionEvent.PointerProperties[]{p},new MotionEvent.PointerCoords[]{c},0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0));
            ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16));
        }
        PhoneBrowserSnapshotTest.settle();
    }
}
