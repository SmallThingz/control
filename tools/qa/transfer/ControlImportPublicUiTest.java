package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ProviderInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowViewRootImpl;
import smallthingz.ui.components.NativeSettingsRow;
import smallthingz.ui.reverb.ReverbAppFeedbackHostView;
import smallthingz.ui.reverb.ReverbSheetButton;

/** Real PhoneActivity Settings/ControlExports import owner with a framework-registered local
 * DocumentsProvider. Source-bound current app classes and retained resource/native harness.
 * Source-only derivative of immutable df41: require current 4e whole-app/R/resource
 * inventory verification, including ControlExports/ControlExportArchive/ControlImportRead;
 * the historical 9155 verifier is not a current execution binding.
 * No private product state/reflection, direct owner calls, fabricated picker state,
 * permission grants, external providers or restore acceptance. Explicit public Robolectric
 * ActivityController/ShadowViewRootImpl focus delivery is HOST_COMPONENT simulation,
 * not spontaneous/physical window-manager admission or registered Android Binder proof.
 * Regular provider descriptors establish parsing/review/cancel, NOT a held pipe/read or
 * provider-close-exception claim: this pinned Robolectric createPipe uses regular files.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, instrumentedPackages={"smallthingz.ui.animation.view"},
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ControlImportPublicUiTest {
    private static final String AUTHORITY="dev.aicore.fixture.documents";
    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private ActivityController<PhoneActivity> lifecycle;
    private FixtureDocumentsProvider provider;
    private Path staging;
    private HomeKeyboardFocusProbe keyboard;

    public static void main(String[] args){
        if(args.length!=0)throw new IllegalArgumentException("One exact import UI method per fresh JVM");
        org.junit.runner.JUnitCore core=new org.junit.runner.JUnitCore();final int[] assumptions={0};
        core.addListener(new org.junit.runner.notification.RunListener(){
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure f){assumptions[0]++;}
        });
        org.junit.runner.Result result=core.run(org.junit.runner.Request.method(ControlImportPublicUiTest.class,
            "malformedProviderThenBrowserReviewCancel"));
        for(org.junit.runner.notification.Failure f:result.getFailures())System.err.println(f.getTrace());
        System.out.println("RESULT run="+result.getRunCount()+" failures="+result.getFailureCount()+" ignored="+result.getIgnoreCount()+" assumptions="+assumptions[0]);
        System.exit(result.wasSuccessful()&&result.getRunCount()==1&&result.getIgnoreCount()==0&&assumptions[0]==0?0:1);
    }

    @After public void close()throws Exception{
        if(root==null)return;
        try{root.verifyIsolation();}finally{
            root.close();
            // Public lifecycle teardown cancels any review left by a setup failure. Observe
            // actual asynchronous cleanup; never delete the app's staging directory ourselves.
            if(staging!=null)awaitWithoutActivity("Owner teardown drains staged data",()->stageEmpty());
        }
    }

    @Test public void malformedProviderThenBrowserReviewCancel()throws Exception{
        root=new ActualPhoneActivityIsolation();
        activity=root.openHome("LIGHT",1f,380,720);
        lifecycle=root.pickerLifecycleController(activity);
        keyboard=new HomeKeyboardFocusProbe(activity,root,new org.json.JSONArray(),"settings-import");
        click(PhoneActivityPublicUi.action(activity,R.string.rc_settings_title));
        assertTrue("Actual Activity Settings route",PhoneActivityPublicUi.isSettings(activity));
        staging=activity.getCacheDir().toPath().resolve("control-import");
        assertTrue("Fresh isolated import staging",stageEmpty());
        Path approved=Path.of(System.getProperty("control.actualActivity.sandboxRoot")).toRealPath();
        assertTrue(activity.getDataDir().toPath().toRealPath().startsWith(approved));
        Map<String,?> committed=new HashMap<>(activity.getSharedPreferences("phone_browser",0).getAll());
        Path profile=activity.getDataDir().toPath().resolve("app_webview");
        Map<String,String> profileBefore=tree(profile);
        Path pending=activity.getNoBackupFilesDir().toPath().resolve("control-browser-restore");
        assertFalse("No committed pending restore",Files.exists(pending));
        registerDocuments();
        await("Public Import becomes available through normal owner readiness",()->importRow().isEnabled()&&importRow().isClickable());

        ShadowActivity.IntentForResult invalid=launchImport();
        deliver(invalid,"invalid");
        String invalidBackup=activity.getString(R.string.rc_transfer_backup_invalid);
        // The real result callback publishes reading synchronously. Do not advance the
        // paused main queue before observing this actual public UI state.
        assertTrue("Actual reading UI",hasLabel(decor(),activity.getString(R.string.rc_transfer_reading)));
        await("Malformed provider backup reaches native invalid feedback",()->hasFeedback(decor(),invalidBackup));
        await("Malformed read releases descriptor and staged data",()->provider.closed.get()==1&&stageEmpty());
        assertEquals(1,provider.opened.get());
        assertTrue(importRow().isEnabled()&&importRow().isClickable());
        snapshot(decor(),"malformed-feedback-retry");

        ShadowActivity.IntentForResult valid=launchImport();
        deliver(valid,"browser");
        assertTrue("Retry publishes reading UI",hasLabel(decor(),activity.getString(R.string.rc_transfer_reading)));
        boolean oldErrorAtRetryAdmission=hasFeedback(decor(),invalidBackup);
        await("Valid browser backup reaches actual review",()->reviewDialog()!=null);
        Dialog review=reviewDialog();assertNotNull(review);
        assertTrue("Browser import actually stages data before review",stageCount()>0);
        await("Provider stream is closed before review ownership",()->provider.closed.get()==2);
        assertEquals(2,provider.opened.get());
        View sheet=review.getWindow().getDecorView();
        // Mirror the already-qualified setup intro framework delivery. Never pause the
        // Activity here: actual onPause intentionally retires this import review.
        assertTrue("Review exists before host focus delivery",review.isShowing()&&sheet.isAttachedToWindow()&&sheet.isShown());
        assertNotNull("Attached dialog owns a framework root",sheet.getParent());
        assertNotSame("Separate Activity and dialog window tokens",decor().getWindowToken(),sheet.getWindowToken());
        lifecycle.windowFocusChanged(false);
        ShadowViewRootImpl dialogRoot=Shadow.extract(sheet.getParent());
        dialogRoot.callWindowFocusChanged(true);
        root.settleLayout(activity);
        assertFalse("Activity focus is not substituted for modal focus",activity.hasWindowFocus());
        assertTrue("Review setup requires real attached focused window after explicit host framework delivery",
            sheet.isAttachedToWindow()&&sheet.isShown()&&sheet.hasWindowFocus());
        View cancel=semanticAction(sheet,activity.getString(R.string.rc_transfer_cancel));
        reachByTab(sheet,cancel,true);
        snapshot(sheet,"browser-review-cancel-focused");
        assertSame("Enter activates only the keyboard-reached Cancel",cancel,sheet.findFocus());
        assertTrue("Keyboard Cancel remains admitted",cancel.isEnabled()&&sheet.hasWindowFocus());
        keyboard.key(sheet,KeyEvent.KEYCODE_ENTER,0);
        root.settleLayout(activity);
        await("Public Cancel dismisses review and restores Import",()->!review.isShowing()&&importRow().isEnabled()&&importRow().isClickable());
        await("Public Cancel discards staged browser backup",()->stageEmpty());
        assertNull(reviewDialog());
        assertEquals("Cancel leaves committed browser preferences unchanged",committed,activity.getSharedPreferences("phone_browser",0).getAll());
        assertEquals("Cancel leaves WebView profile unchanged",profileBefore,tree(profile));
        assertFalse("Cancel never queues a browser restore",Files.exists(pending));
        // Restore the Activity window only after actual Cancel dismissed the dialog.
        lifecycle.windowFocusChanged(true);
        root.settleLayout(activity);
        assertTrue("Activity receives framework focus after modal dismissal",activity.hasWindowFocus());
        boolean oldErrorAfterCancel=hasFeedback(decor(),invalidBackup);
        reachByTab(decor(),importRow());
        snapshot(decor(),"cancelled-review-import-ready");
        assertFalse("The prior malformed-backup error cannot resurface after review Cancel",oldErrorAfterCancel);
        assertFalse("Admitting the next backup retires the earlier malformed-backup error",oldErrorAtRetryAdmission);
        assertLocalizedImportErrorsAreDistinctFromExportPicker();
        System.out.println("IMPORT_UI HOST_COMPONENT explicit-framework-window-focus/malformed-failure/public-retry/browser-review/Tab-Enter-Cancel/staging-cleanup/committed-data-unchanged PASS");
        System.out.println("PROVIDER regular-descriptor opened="+provider.opened.get()+" closed="+provider.closed.get()+"; no blocked-read or close-exception qualification");
    }

    private void assertLocalizedImportErrorsAreDistinctFromExportPicker(){
        Resources base=activity.getResources();
        int importPicker=base.getIdentifier("rc_transfer_import_picker_failed","string",
            base.getResourcePackageName(R.string.rc_transfer_backup_invalid));
        assertTrue("Linked resources include a distinct import picker error",importPicker!=0);
        for(String tag:List.of("en","ar","de","es","fa","fr","hi","id","it","ja","ko","pa-IN",
            "pl","pt","pt-BR","ru","tr","vi","zh-CN","zh-TW")){
            Configuration configuration=new Configuration(base.getConfiguration());
            configuration.setLocale(Locale.forLanguageTag(tag));
            Resources localized=activity.createConfigurationContext(configuration).getResources();
            String exportPicker=localized.getString(R.string.rc_transfer_picker_failed).trim();
            for(int error:new int[]{importPicker,R.string.rc_transfer_backup_unavailable,R.string.rc_transfer_backup_invalid})
                assertNotEquals("Import dismissal must preserve export picker feedback in "+tag,exportPicker,localized.getString(error).trim());
        }
    }

    private void registerDocuments()throws Exception{
        Context app=activity.getApplicationContext();
        Path files=Files.createDirectory(app.getCacheDir().toPath().resolve("fixture-documents"));
        Files.write(files.resolve("invalid.zip"),archive(999));Files.write(files.resolve("browser.zip"),archive(2));
        provider=new FixtureDocumentsProvider();provider.documents.put("invalid",files.resolve("invalid.zip").toFile());provider.documents.put("browser",files.resolve("browser.zip").toFile());
        ProviderInfo info=new ProviderInfo();info.authority=AUTHORITY;info.name=FixtureDocumentsProvider.class.getName();
        info.packageName=app.getPackageName();info.applicationInfo=app.getApplicationInfo();info.exported=true;info.enabled=true;info.grantUriPermissions=true;
        info.readPermission=android.Manifest.permission.MANAGE_DOCUMENTS;info.writePermission=android.Manifest.permission.MANAGE_DOCUMENTS;
        Shadows.shadowOf(app.getPackageManager()).addOrUpdateProvider(info);
        Shadows.shadowOf(app.getPackageManager()).addIntentFilterForProvider(new ComponentName(info.packageName,info.name),new IntentFilter(DocumentsContract.PROVIDER_INTERFACE));
        provider.attachInfo(app,info);ShadowContentResolver.registerProviderInternal(AUTHORITY,provider);
        for(String id:new String[]{"invalid","browser"})assertTrue("Real DocumentsContract provider admission",DocumentsContract.isDocumentUri(app,DocumentsContract.buildDocumentUri(AUTHORITY,id)));
    }
    private static byte[] archive(int schema)throws IOException{
        String manifest="{\"schemaVersion\":"+schema+",\"webViewProfilePresent\":false,\"blockAds\":true,\"cookiesAllowed\":true,\"unblockedOrigins\":[],\"protectedMediaOrigins\":[],\"recentVisits\":[],\"sitePermissions\":[]}";
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)){ZipEntry entry=new ZipEntry("browser-settings.json");entry.setTime(0);zip.putNextEntry(entry);zip.write(manifest.getBytes(StandardCharsets.UTF_8));zip.closeEntry();}
        return bytes.toByteArray();
    }
    private ShadowActivity.IntentForResult launchImport()throws Exception{
        View row=importRow();reachByTab(decor(),row);assertTrue(row.isEnabled());click(row);
        ShadowActivity.IntentForResult launched=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull("Actual public Import launches picker",launched);
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,launched.intent.getAction());assertTrue(launched.intent.hasCategory(Intent.CATEGORY_OPENABLE));assertEquals("*/*",launched.intent.getType());
        assertEquals("Observe production request code, never inject it",43,launched.requestCode);return launched;
    }
    private void deliver(ShadowActivity.IntentForResult launch,String id){
        Uri uri=DocumentsContract.buildDocumentUri(AUTHORITY,id);
        Shadows.shadowOf(activity).receiveResult(launch.intent,Activity.RESULT_OK,new Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }
    private View decor(){return activity.getWindow().getDecorView();}
    private View importRow(){
        View found=null;String label=activity.getString(R.string.rc_transfer_import_backup);
        for(View v:PhoneActivityPublicUi.views(decor()))if(v instanceof NativeSettingsRow&&v.isAttachedToWindow()&&v.isShown()&&label.contentEquals(((NativeSettingsRow)v).getTitleView().getText())){assertNull(found);found=v;}
        assertNotNull("Actual Settings transfer row",found);return found;
    }
    private Dialog reviewDialog(){Dialog dialog=ShadowDialog.getLatestDialog();return dialog!=null&&dialog.isShowing()&&dialog.getWindow()!=null&&hasLabel(dialog.getWindow().getDecorView(),activity.getString(R.string.rc_transfer_import_browser_title))?dialog:null;}
    private void reachByTab(View window,View target)throws Exception{
        reachByTab(window,target,false);
    }
    private void reachByTab(View window,View target,boolean requireArrivalByTab)throws Exception{
        int bound=window.getFocusables(View.FOCUS_FORWARD).size()+2;
        boolean arrivedByTab=false;
        for(int i=0;i<bound;i++){
            if(window.findFocus()==target&&(!requireArrivalByTab||arrivedByTab)){Rect rect=new Rect();assertTrue("Keyboard target visibly reachable",target.isAttachedToWindow()&&target.isShown()&&target.getGlobalVisibleRect(rect)&&!rect.isEmpty());return;}
            View before=window.findFocus();
            keyboard.key(window,KeyEvent.KEYCODE_TAB,0);root.settleLayout(activity);
            // A pre-focused Cancel or a Tab that leaves focus unchanged cannot qualify.
            if(before!=target&&window.findFocus()==target){
                arrivedByTab=true;
                if(requireArrivalByTab)System.out.println("IMPORT_KEYBOARD Cancel reached by observed framework Tab transition; tabs="+(i+1));
            }
        }
        fail("Ordinary framework Tab must reach native transfer action"+(requireArrivalByTab?" through an observed focus transition":""));
    }
    private void click(View view)throws Exception{assertTrue(view.isAttachedToWindow()&&view.isShown()&&view.isEnabled());assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));root.settleLayout(activity);}
    private static boolean hasLabel(View scope,String label){
        for(View v:PhoneActivityPublicUi.views(scope)){if(!v.isAttachedToWindow()||!v.isShown())continue;AccessibilityNodeInfo n=v.createAccessibilityNodeInfo();if(n==null)continue;try{if(label.contentEquals(n.getText()==null?"":n.getText())||label.contentEquals(n.getContentDescription()==null?"":n.getContentDescription()))return true;}finally{n.recycle();}}
        return false;
    }
    private static boolean hasFeedback(View scope,String label){
        for(View view:PhoneActivityPublicUi.views(scope))
            if(view instanceof ReverbAppFeedbackHostView&&hasLabel(view,label))return true;
        return false;
    }
    private static View semanticAction(View scope,String label){
        View found=null;
        for(View view:PhoneActivityPublicUi.views(scope)){
            if(!(view instanceof ReverbSheetButton)||!view.isAttachedToWindow()||!view.isShown())continue;
            View surface=((ReverbSheetButton)view).getAccessibilitySemanticView();
            assertSame("Sheet action surface belongs to its public wrapper",view,surface.getParent());
            ArrayList<View> semanticChildren=new ArrayList<>();
            surface.addChildrenForAccessibility(semanticChildren);
            int labels=0;
            for(View child:semanticChildren){
                if(!child.isAttachedToWindow()||!child.isShown())continue;
                // Require the advertised semantic child to remain in this surface's real tree.
                boolean descendant=false;
                for(View ancestor=child;ancestor.getParent() instanceof View;){
                    ancestor=(View)ancestor.getParent();
                    if(ancestor==surface){descendant=true;break;}
                }
                assertTrue("Semantic label belongs to the actual sheet action",descendant);
                AccessibilityNodeInfo childNode=child.createAccessibilityNodeInfo();
                if(childNode==null)continue;
                try{if(label.contentEquals(childNode.getText()==null?"":childNode.getText())||
                    label.contentEquals(childNode.getContentDescription()==null?"":childNode.getContentDescription()))labels++;}
                finally{childNode.recycle();}
            }
            if(labels==0)continue;
            assertEquals("One exact semantic label on the sheet action",1,labels);
            Rect visible=new Rect();
            assertTrue("Sheet action is attached, shown, enabled and visibly bounded",
                surface.isAttachedToWindow()&&surface.isShown()&&surface.isEnabled()&&
                surface.getGlobalVisibleRect(visible)&&!visible.isEmpty());
            AccessibilityNodeInfo node=surface.createAccessibilityNodeInfo();
            assertNotNull("Actual sheet action exposes its public semantic node",node);
            try{
                assertTrue("Actual sheet action is enabled and visible to accessibility",node.isEnabled()&&node.isVisibleToUser());
                assertTrue("Actual sheet action advertises ACTION_CLICK",node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
            }finally{node.recycle();}
            assertNull("Unique native semantic action: "+label,found);found=surface;
        }
        assertNotNull("Native semantic action: "+label,found);return found;
    }
    private void await(String message,BooleanSupplier predicate)throws Exception{
        long deadline=System.nanoTime()+10_000_000_000L;do{if(predicate.getAsBoolean())return;root.settleLayout(activity);Thread.sleep(10);}while(System.nanoTime()<deadline);assertTrue(message,predicate.getAsBoolean());
    }
    private void awaitWithoutActivity(String message,BooleanSupplier predicate)throws Exception{
        long deadline=System.nanoTime()+10_000_000_000L;do{if(predicate.getAsBoolean())return;Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16));Thread.sleep(10);}while(System.nanoTime()<deadline);assertTrue(message,predicate.getAsBoolean());
    }
    private long stageCount(){try{if(!Files.exists(staging))return 0;try(java.util.stream.Stream<Path> paths=Files.list(staging)){return paths.count();}}catch(IOException e){throw new AssertionError(e);}}
    private boolean stageEmpty(){return stageCount()==0;}
    private static Map<String,String> tree(Path root)throws Exception{
        Map<String,String> result=new HashMap<>();if(!Files.exists(root))return result;
        try(java.util.stream.Stream<Path> paths=Files.walk(root)){for(Path p:(Iterable<Path>)paths::iterator){assertFalse("Fresh profile contains no symlinks",Files.isSymbolicLink(p));String name=root.relativize(p).toString();if(Files.isDirectory(p))result.put(name,"directory");else result.put(name,java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))));}}return result;
    }
    private void snapshot(View view,String name)throws Exception{
        Bitmap image=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        try{view.draw(new Canvas(image));try(OutputStream output=Files.newOutputStream(Path.of(System.getProperty("control.import.output"),name+".png"))){assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,output));}}finally{image.recycle();}
    }

    /** Ordinary real ContentProvider descriptors backed by isolated local test documents. */
    public static final class FixtureDocumentsProvider extends DocumentsProvider {
        final Map<String,File> documents=new HashMap<>();final AtomicInteger opened=new AtomicInteger(),closed=new AtomicInteger();
        @Override public boolean onCreate(){return true;}
        @Override public Cursor queryRoots(String[] projection){return new MatrixCursor(projection!=null?projection:new String[]{DocumentsContract.Root.COLUMN_ROOT_ID,DocumentsContract.Root.COLUMN_DOCUMENT_ID});}
        @Override public Cursor queryChildDocuments(String parent,String[] projection,String sortOrder){return new MatrixCursor(columns(projection));}
        @Override public Cursor queryDocument(String id,String[] projection)throws FileNotFoundException{
            File file=document(id);String[] columns=columns(projection);MatrixCursor cursor=new MatrixCursor(columns);Object[] row=new Object[columns.length];for(int i=0;i<columns.length;i++){switch(columns[i]){case DocumentsContract.Document.COLUMN_DOCUMENT_ID:row[i]=id;break;case DocumentsContract.Document.COLUMN_DISPLAY_NAME:row[i]=file.getName();break;case DocumentsContract.Document.COLUMN_MIME_TYPE:row[i]="application/zip";break;case DocumentsContract.Document.COLUMN_SIZE:row[i]=file.length();break;case DocumentsContract.Document.COLUMN_FLAGS:row[i]=0;break;default:row[i]=null;}}cursor.addRow(row);return cursor;
        }
        @Override public ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal signal)throws FileNotFoundException{
            if(!"r".equals(mode))throw new FileNotFoundException("Read-only fixture document");if(signal!=null)signal.throwIfCanceled();
            try{ParcelFileDescriptor fd=ParcelFileDescriptor.open(document(id),ParcelFileDescriptor.MODE_READ_ONLY,new Handler(Looper.getMainLooper()),error->closed.incrementAndGet());opened.incrementAndGet();return fd;}catch(IOException e){FileNotFoundException failure=new FileNotFoundException("Fixture document open");failure.initCause(e);throw failure;}
        }
        private File document(String id)throws FileNotFoundException{File file=documents.get(id);if(file==null)throw new FileNotFoundException(id);return file;}
        private static String[] columns(String[] p){return p!=null?p:new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_FLAGS};}
    }
}
