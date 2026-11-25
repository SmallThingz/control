package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebView;
import android.webkit.WebBackForwardList;
import android.widget.EditText;
import android.widget.ImageView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import smallthingz.ui.reverb.ReverbBrowserChrome;
import smallthingz.ui.reverb.ReverbBrowserPanelTabs;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Fixed public document, one fresh owner, no Apply or recreation. Not keyboard delivery or performance QA. */
@RunWith(AndroidJUnit4.class)
public final class ControlPhysicalBrowserPreviewTest {
    private static final String PAGE = ControlBrowserPreviewGuard.PAGE;
    private ControlPhysicalRunner runner;
    private Activity owner;
    private String nonce;
    private ReverbBrowserChrome browser;
    private WebView renderer;
    private String observedTitle;
    private final Map<String, byte[]> images = new LinkedHashMap<>();

    @Test public void publicExamplePageProducesVisibleTabBitmap() throws Throwable {
        require(InstrumentationRegistry.getInstrumentation() instanceof ControlPhysicalRunner, "Exact physical runner");
        runner = (ControlPhysicalRunner) InstrumentationRegistry.getInstrumentation();
        Throwable failure = null;
        boolean completed = false;
        try {
            owner = runner.launch();
            while (!main(() -> runner.readyActivity() == owner && owner.getWindow().getDecorView().isLaidOut())) {
                main(() -> { runner.assertBrowserAwaitingReady(owner); return null; });
                if (Thread.currentThread().isInterrupted()) throw new AssertionError("Initial readiness interrupted");
                SystemClock.sleep(20); // no input/capture before positive focused readiness
            }
            main(() -> {
                own(); nonce = runner.browserNonce(owner);
                click(owner.getWindow().getDecorView(), "rc_open_browser");
                return null;
            });
            waitFor(() -> {
                own(); List<ReverbBrowserChrome> found = typed(owner.getWindow().getDecorView(), ReverbBrowserChrome.class);
                if (found.isEmpty()) return false;
                require(found.size() == 1, "One actual Browser"); browser = found.get(0); return true;
            });
            main(() -> {
                own(); require(typed(browser, WebView.class).isEmpty(), "Fresh blank renderer only; no restored private page");
                require(textPresent(browser, "rc_browser_history_empty"), "Fresh empty history required; do not inspect existing visits");
                expectTabCount(1);
                EditText edit = address(); require(edit.length() == 0, "Fresh empty address");
                Bundle text = new Bundle();
                text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, PAGE);
                require(edit.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text), "Public address set-text rejected");
                require(PAGE.contentEquals(edit.getText()), "Address text mismatch");
                own(); require(owned(edit), "Address ownership lost");
                require((edit.getImeOptions() & EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_GO, "Normal Go action required");
                edit.onEditorAction(EditorInfo.IME_ACTION_GO); // normal app listener, no global IME input or direct loadUrl
                return null;
            });
            waitFor(this::pageReady);
            AtomicBoolean visual = new AtomicBoolean();
            main(() -> { own(); require(pageReady(), "Page changed before visual callback");
                renderer.postVisualStateCallback(1L, new WebView.VisualStateCallback() {
                    @Override public void onComplete(long requestId) {
                        if (requestId == 1L) visual.set(true);
                    }
                }); return null; });
            waitFor(() -> pageReady() && visual.get() && !renderer.isLayoutRequested());
            waitFor(() -> pageReady() && settled(renderer));
            committedFrame(renderer);
            captureWindowRegion("page.png", renderer);
            main(() -> {
                own(); require(pageReady(), "Page changed before Tabs");
                Bundle ready=new Bundle();ready.putString("browser_preview_url",PAGE);
                ready.putBoolean("browser_preview_secure_public_state",true);ready.putBoolean("browser_preview_visual_callback",visual.get());
                ready.putInt("browser_preview_renderer_width",renderer.getWidth());ready.putInt("browser_preview_renderer_height",renderer.getHeight());
                ready.putString("browser_preview_nonce",nonce);runner.phase("browser_preview_page_ready",ready);
                click(browser,"rc_browser_tabs"); return null;
            });
            final ReverbBrowserPanelTabs<?>[] panel = new ReverbBrowserPanelTabs<?>[1];
            waitFor(() -> {
                own(); List<ReverbBrowserPanelTabs> found=typed(browser,ReverbBrowserPanelTabs.class);
                if (found.isEmpty()) return false;
                require(found.size()==1,"One actual tab panel"); panel[0]=found.get(0);
                return settled(panel[0]);
            });
            Bitmap preview = main(() -> {
                own(); require(renderer != null && PAGE.equals(renderer.getUrl()), "Renderer document changed in overview");
                String expectedTab = observedTitle.equals("https://example.com") ? observedTitle : observedTitle + ", https://example.com";
                View tab = action(panel[0],expectedTab);
                require(owned(tab), "Actual title/origin row not visible");
                AccessibilityNodeInfo tabNode = tab.createAccessibilityNodeInfo();require(tabNode != null,"Tab public node");
                try {require(label("rc_browser_current_tab").contentEquals(tabNode.getStateDescription()==null?"":tabNode.getStateDescription()),"Current page tab state");}
                finally {tabNode.recycle();}
                List<ImageView> images=typed(panel[0],ImageView.class);
                List<ImageView> bitmaps=new ArrayList<>();
                for(ImageView image:images) if(image.getScaleType()==ImageView.ScaleType.MATRIX
                        && image.getImageTintList()==null && image.getDrawable() instanceof BitmapDrawable) bitmaps.add(image);
                require(bitmaps.size()==1,"Exactly one real bitmap branch; fallback/ambiguous image is not a preview");
                ImageView image=bitmaps.get(0); require(owned(image),"Preview not wholly owned/visible");
                Bitmap bitmap=((BitmapDrawable)image.getDrawable()).getBitmap();
                require(bitmap!=null && !bitmap.isRecycled() && bitmap.getWidth()==256
                        && bitmap.getHeight()>0 && bitmap.getHeight()<=256,"Actual production preview dimensions");
                Bundle proof=new Bundle();proof.putString("browser_preview_nonce",nonce);
                proof.putBoolean("browser_preview_bitmap_branch",true);proof.putInt("browser_preview_bitmap_width",bitmap.getWidth());
                proof.putInt("browser_preview_bitmap_height",bitmap.getHeight());proof.putBoolean("browser_preview_fallback",false);
                runner.phase("browser_preview_bitmap_observed",proof);
                Bitmap copy=bitmap.copy(Bitmap.Config.ARGB_8888,false); require(copy!=null,"Preview copy failed");
                return copy;
            });
            try { retain("preview.png",preview); } finally {preview.recycle();}
            committedFrame(panel[0]);
            captureWindowRegion("overview.png",panel[0]);
            main(() -> { own(); require(PAGE.equals(renderer.getUrl()),"Final public URL changed"); return null; });
            require(images.size()==3,"All three scoped images required");
            completed = true;
        } catch(Throwable problem) {
            failure=problem;runner.browserFailure(problem);
        } finally {
            try { runner.finishOwnedActivities(); }
            catch(Throwable problem) { runner.browserFailure(problem); if(failure==null)failure=problem;else failure.addSuppressed(problem); }
            // Export only these already captured own-window images, after owned cleanup. Never a broad file reader.
            try {
                for(Map.Entry<String,byte[]> image:images.entrySet()) export(image.getKey(),image.getValue());
                Bundle result=new Bundle();result.putBoolean("browser_preview_steps_complete",completed && failure==null);
                result.putBoolean("browser_preview_visual_qualification",false); // root must inspect real page vs thumbnail content
                result.putBoolean("browser_preview_keyboard_delivery",false);
                result.putString("browser_preview_url",PAGE);result.putInt("browser_preview_image_count",images.size());
                result.putString("browser_preview_nonce",nonce);
                runner.addResults(result);runner.phase("browser_preview_case_result",result);
            } catch(Throwable problem) { runner.browserFailure(problem);if(failure==null)failure=problem;else failure.addSuppressed(problem); }
            images.clear();
        }
        if(failure!=null)throw failure;
    }

    private <T> T main(Supplier<T> operation) { return ControlPhysicalUi.main(runner,operation); }
    private void waitFor(BooleanSupplier predicate) {
        while(!main(predicate::getAsBoolean)) {
            if(Thread.currentThread().isInterrupted())throw new AssertionError("Interrupted; no retry");
            main(() -> { own();return null; });
            SystemClock.sleep(20); // condition polling only, no fabricated completion or copied network deadline
        }
    }
    private void own() {
        require(owner!=null && runner.readyActivity()==owner,"Current positive Browser owner required");
        runner.assertOnlyBaseWindow(owner);runner.assertImeUnchanged();
        View decor=owner.getWindow().getDecorView();
        WindowInsets insets=decor.getRootWindowInsets();
        require(insets!=null && !insets.isVisible(WindowInsets.Type.ime()),"No unexpected IME window");
        require((owner.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)==0,"Secure window not captured");
    }
    private boolean settled(View view) {
        if (!owned(view)) return false;
        for (View current = view; current != null; current = current.getParent() instanceof View ? (View)current.getParent() : null) {
            if (!current.isLaidOut() || current.isLayoutRequested() || current.getAlpha()!=1f
                    || current.getTranslationX()!=0f || current.getTranslationY()!=0f || current.getScaleX()!=1f
                    || current.getScaleY()!=1f || current.getRotation()!=0f
                    || (current.getAnimation()!=null && !current.getAnimation().hasEnded())) return false;
        }
        return true;
    }
    private boolean owned(View view) {
        if(view==null || !view.isAttachedToWindow() || !view.isShown() || !view.hasWindowFocus()
                || view.getRootView()!=owner.getWindow().getDecorView() || view.getWindowToken()!=owner.getWindow().getDecorView().getWindowToken())return false;
        Rect visible=new Rect();return view.getGlobalVisibleRect(visible) && visible.width()==view.getWidth()
                && visible.height()==view.getHeight() && view.getWidth()>0 && view.getHeight()>0;
    }
    private EditText address() {
        List<EditText> found=new ArrayList<>();String hint=label("rc_browser_address_hint");
        for(EditText editor:typed(browser,EditText.class))if(hint.contentEquals(editor.getHint()==null?"":editor.getHint()))found.add(editor);
        require(found.size()==1,"Unique public address hint");EditText edit=found.get(0);
        require(owned(edit) && edit.isEnabled(),"Address ownership/enabled");
        AccessibilityNodeInfo n=edit.createAccessibilityNodeInfo();require(n!=null,"Address public node");
        try {require(n.isEditable() && n.isEnabled() && n.isVisibleToUser(),"Editable public address");}finally{n.recycle();}
        return edit;
    }
    private void click(View root,String resource) {
        own();View view=action(root,label(resource));require(owned(view),"Action not wholly owned/visible");
        AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();require(node!=null,"Action node");
        try {require(node.isVisibleToUser() && node.isEnabled() && node.isClickable(),"Enabled visible action");}finally{node.recycle();}
        require(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null),"Normal action rejected");
    }
    private View action(View root,String text) {
        List<View> matches=new ArrayList<>();
        for(View view:views(root)) {
            if(!view.isClickable() || !view.isShown())continue;
            AccessibilityNodeInfo n=view.createAccessibilityNodeInfo();if(n==null)continue;
            try {if(text.contentEquals(n.getText()==null?"":n.getText()) || text.contentEquals(n.getContentDescription()==null?"":n.getContentDescription()))matches.add(view);}
            finally{n.recycle();}
        }
        require(matches.size()==1,"Unique public action label");return matches.get(0);
    }
    private boolean textPresent(View root,String resource) {return textValuePresent(root,label(resource));}
    private boolean textValuePresent(View root,String text) {
        for(View view:views(root)) {
            if(!view.isShown() || view instanceof EditText)continue;
            AccessibilityNodeInfo n=view.createAccessibilityNodeInfo();if(n==null)continue;
            try {if(n.isVisibleToUser() && (text.contentEquals(n.getText()==null?"":n.getText())
                    || text.contentEquals(n.getContentDescription()==null?"":n.getContentDescription())))return true;}
            finally{n.recycle();}
        }
        return false;
    }
    private void expectTabCount(int count) {
        View tabs=action(browser,label("rc_browser_tabs"));AccessibilityNodeInfo n=tabs.createAccessibilityNodeInfo();require(n!=null,"Tabs node");
        int id=owner.getResources().getIdentifier("rc_browser_tab_count","plurals",owner.getPackageName());require(id!=0,"Tab plural resource");
        String expected=owner.getResources().getQuantityString(id,count,count);
        try {require(expected.contentEquals(n.getStateDescription()==null?"":n.getStateDescription()),"Fresh single tab state");}finally{n.recycle();}
    }
    @SuppressWarnings("deprecation")
    private boolean pageReady() {
        own();List<WebView> found=typed(browser,WebView.class);if(found.isEmpty())return false;
        require(found.size()==1,"One visible renderer");WebView web=found.get(0);
        if(renderer!=null)require(renderer==web,"Renderer replaced");renderer=web;
        for(View view:views(browser)) if(view.isShown() && view.getAccessibilityLiveRegion()!=View.ACCESSIBILITY_LIVE_REGION_NONE) {
            AccessibilityNodeInfo n=view.createAccessibilityNodeInfo();if(n==null)continue;
            try {require(!n.isVisibleToUser() || n.getText()==null || n.getText().length()==0,"Native Browser status/error");}finally{n.recycle();}
        }
        String url=web.getUrl();if(url!=null)require(PAGE.equals(url),"Only exact public URL admitted; redirect not qualified");
        if(!owned(web) || !PAGE.equals(url) || web.getProgress()!=100 || web.getCertificate()==null
                || web.getContentHeight()<=0 || web.getTitle()==null || web.getTitle().trim().isEmpty())return false;
        if(!PAGE.contentEquals(address().getText()))return false;
        View site=action(browser,label("browser_site_information"));AccessibilityNodeInfo n=site.createAccessibilityNodeInfo();if(n==null)return false;
        try {if(!label("rc_browser_connection_secure").contentEquals(n.getStateDescription()==null?"":n.getStateDescription()))return false;}finally{n.recycle();}
        WebBackForwardList history=web.copyBackForwardList();
        require(history.getSize()==1 && history.getCurrentIndex()==0,"No adopted or unexpected renderer history");
        if(history.getCurrentItem()==null || !PAGE.equals(history.getCurrentItem().getUrl()) || !web.getTitle().equals(history.getCurrentItem().getTitle()))return false;
        observedTitle=web.getTitle();return true;
    }
    private String label(String name) {
        int id=owner.getResources().getIdentifier(name,"string",owner.getPackageName());require(id!=0,"Required public resource");return owner.getString(id);
    }
    private static List<View> views(View root) {
        List<View> all=new ArrayList<>();all.add(root);
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++)all.addAll(views(((ViewGroup)root).getChildAt(i)));
        return all; // public enumeration, never fixed/private child indices
    }
    private static <T> List<T> typed(View root,Class<T> type) {
        List<T> found=new ArrayList<>();for(View v:views(root))if(type.isInstance(v) && v.isShown() && v.isAttachedToWindow())found.add(type.cast(v));return found;
    }
    private void committedFrame(View view) {
        AtomicBoolean committed=new AtomicBoolean();
        main(() -> {
            own();require(settled(view) && view.isHardwareAccelerated(),"Owned hardware-rendered frame required");
            view.getViewTreeObserver().registerFrameCommitCallback(() -> committed.set(true));
            view.invalidate();return null;
        });
        waitFor(() -> committed.get() && settled(view));
    }
    private void captureWindowRegion(String name,View view) {
        AtomicInteger result=new AtomicInteger(-1);AtomicBoolean abandoned=new AtomicBoolean();
        final Bitmap[] bitmap=new Bitmap[1];
        final Rect[] requestedRegion=new Rect[1];
        try {
            main(() -> {
                own();require(settled(view),"Stable fully visible owned capture region");
                int[] xy=new int[2];view.getLocationInWindow(xy);Rect region=new Rect(xy[0],xy[1],xy[0]+view.getWidth(),xy[1]+view.getHeight());
                View decor=owner.getWindow().getDecorView();int[] origin=new int[2];decor.getLocationInWindow(origin);
                require(new Rect(origin[0],origin[1],origin[0]+decor.getWidth(),origin[1]+decor.getHeight()).contains(region),"No pixels outside owned Window");
                requestedRegion[0]=new Rect(region);
                bitmap[0]=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
                PixelCopy.request(owner.getWindow(),region,bitmap[0],code -> {
                    result.set(code);if(abandoned.get())bitmap[0].recycle();
                },new Handler(Looper.getMainLooper()));
                Bundle scope=new Bundle();scope.putString("browser_preview_image",name);scope.putString("browser_preview_window_rect",region.flattenToString());
                scope.putString("browser_preview_nonce",nonce);scope.putInt("browser_preview_task",owner.getTaskId());
                runner.phase("browser_preview_copy_requested",scope);return null;
            });
            waitFor(() -> result.get()!=-1);
            require(result.get()==PixelCopy.SUCCESS,"Owned PixelCopy failed; no retry");
            main(() -> {
                own();require(settled(view),"Owner/region lost during PixelCopy");int[] now=new int[2];view.getLocationInWindow(now);
                require(requestedRegion[0].equals(new Rect(now[0],now[1],now[0]+view.getWidth(),now[1]+view.getHeight())),"Capture region changed");return null;
            });
            retain(name,bitmap[0]);
        } finally {
            // Main-thread handoff prevents recycling a bitmap while PixelCopy still writes it.
            main(() -> {abandoned.set(true);if(bitmap[0]!=null && result.get()!=-1 && !bitmap[0].isRecycled())bitmap[0].recycle();return null;});
        }
    }
    private void retain(String name,Bitmap bitmap) {
        require(!images.containsKey(name),"One capture per artifact");ByteArrayOutputStream out=new ByteArrayOutputStream();
        require(bitmap.compress(Bitmap.CompressFormat.PNG,100,out),"PNG encode failed");images.put(name,out.toByteArray());
    }
    private void export(String name,byte[] bytes) throws Exception {
        require(name.equals("page.png") || name.equals("preview.png") || name.equals("overview.png"),"Exact owned artifact only");
        String sha=hex(MessageDigest.getInstance("SHA-256").digest(bytes));Bundle begin=imageRow(name);
        begin.putLong("browser_image_bytes",bytes.length);begin.putString("browser_image_sha256",sha);
        begin.putString("browser_image_encoding","png-base64-chunks-v1");runner.phase("browser_image_begin",begin);
        int chunks=0;for(int offset=0;offset<bytes.length;offset+=8192) {
            Bundle part=imageRow(name);part.putInt("browser_image_index",chunks++);
            part.putString("browser_image_base64",Base64.encodeToString(bytes,offset,Math.min(8192,bytes.length-offset),Base64.NO_WRAP));runner.phase("browser_image_chunk",part);
        }
        Bundle end=imageRow(name);end.putInt("browser_image_chunks",chunks);end.putLong("browser_image_bytes",bytes.length);
        end.putString("browser_image_sha256",sha);end.putBoolean("browser_image_complete",true);runner.phase("browser_image_end",end);
    }
    private Bundle imageRow(String name) {Bundle b=new Bundle();b.putString("browser_preview_image",name);b.putString("browser_preview_nonce",nonce);return b;}
    private static String hex(byte[] bytes) {StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return s.toString();}
    private static void require(boolean yes,String message) {if(!yes)throw new AssertionError(message);}
}
