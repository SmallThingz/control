package dev.aicore.app.phone.browser;

import android.annotation.TargetApi;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
import android.credentials.GetCredentialResponse;
import android.graphics.Matrix;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.OutcomeReceiver;
import android.view.ViewStructure;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillValue;
import java.util.function.Consumer;
import java.util.function.Function;

/** Forwarding wrapper for the actual form and its direct virtual fields.
 * Chromium calls setWebDomain with the complete origin on both; Android's
 * AssistStructure drops the port. Capture only that canonical origin, never
 * field text/values, and preserve the original platform delegate and IDs. */
@TargetApi(34)
final class BrowserAutofillStructure extends ViewStructure {
    private final ViewStructure delegate;
    private static final String FIELD_ORIGIN = "app.smallthingz.control.autofill.FIELD_ORIGIN";
    private final Consumer<String> domain;
    private final Function<String,String> canonical;
    private final boolean directField;
    private int domainCalls;
    BrowserAutofillStructure(ViewStructure delegate, Consumer<String> domain, Function<String,String> canonical) {
        this(delegate,domain,canonical,false);
    }
    private BrowserAutofillStructure(ViewStructure delegate,Consumer<String> domain,
            Function<String,String> canonical,boolean directField) {
        this.delegate=delegate;
        this.domain=domain;
        this.canonical=canonical;
        this.directField=directField;
        if (directField && delegate.hasExtras()) delegate.getExtras().remove(FIELD_ORIGIN);
    }
    @Override public void setWebDomain(String value) {
        delegate.setWebDomain(value);
        if (!directField) { domain.accept(value); return; }
        domainCalls++;
        if (delegate.hasExtras()) delegate.getExtras().remove(FIELD_ORIGIN);
        if (domainCalls!=1 || value==null) return;
        String exact=canonical.apply(value);
        if (exact!=null) delegate.getExtras().putString(FIELD_ORIGIN,exact);
    }
    private ViewStructure field(ViewStructure child) {
        // WebView forms are flat. Nested children are not eligible for MyPass.
        return directField || child==null ? child : new BrowserAutofillStructure(child,domain,canonical,true);
    }
    @Override public int addChildCount(int n) { return delegate.addChildCount(n); }
    @Override public void asyncCommit() { delegate.asyncCommit(); }
    @Override public ViewStructure asyncNewChild(int i) { return field(delegate.asyncNewChild(i)); }
    @Override public AutofillId getAutofillId() { return delegate.getAutofillId(); }
    @Override public int getChildCount() { return delegate.getChildCount(); }
    @Override public Bundle getExtras() { return delegate.getExtras(); }
    @Override public CharSequence getHint() { return delegate.getHint(); }
    @Override public CharSequence getText() { return delegate.getText(); }
    @Override public int getTextSelectionEnd() { return delegate.getTextSelectionEnd(); }
    @Override public int getTextSelectionStart() { return delegate.getTextSelectionStart(); }
    @Override public boolean hasExtras() { return delegate.hasExtras(); }
    @Override public ViewStructure newChild(int i) { return field(delegate.newChild(i)); }
    @Override public HtmlInfo.Builder newHtmlInfoBuilder(String tag) { return delegate.newHtmlInfoBuilder(tag); }
    @Override public void setAccessibilityFocused(boolean v) { delegate.setAccessibilityFocused(v); }
    @Override public void setActivated(boolean v) { delegate.setActivated(v); }
    @Override public void setAlpha(float v) { delegate.setAlpha(v); }
    @Override public void setAutofillHints(String[] v) { delegate.setAutofillHints(v); }
    @Override public void setAutofillId(AutofillId v) { delegate.setAutofillId(v); }
    @Override public void setAutofillId(AutofillId v, int i) { delegate.setAutofillId(v,i); }
    @Override public void setAutofillOptions(CharSequence[] v) { delegate.setAutofillOptions(v); }
    @Override public void setAutofillType(int v) { delegate.setAutofillType(v); }
    @Override public void setAutofillValue(AutofillValue v) { delegate.setAutofillValue(v); }
    @Override public void setCheckable(boolean v) { delegate.setCheckable(v); }
    @Override public void setChecked(boolean v) { delegate.setChecked(v); }
    @Override public void setChildCount(int v) { delegate.setChildCount(v); }
    @Override public void setClassName(String v) { delegate.setClassName(v); }
    @Override public void setClickable(boolean v) { delegate.setClickable(v); }
    @Override public void setContentDescription(CharSequence v) { delegate.setContentDescription(v); }
    @Override public void setContextClickable(boolean v) { delegate.setContextClickable(v); }
    @Override public void setDataIsSensitive(boolean v) { delegate.setDataIsSensitive(v); }
    @Override public void setDimens(int l,int t,int sx,int sy,int w,int h) { delegate.setDimens(l,t,sx,sy,w,h); }
    @Override public void setElevation(float v) { delegate.setElevation(v); }
    @Override public void setEnabled(boolean v) { delegate.setEnabled(v); }
    @Override public void setFocusable(boolean v) { delegate.setFocusable(v); }
    @Override public void setFocused(boolean v) { delegate.setFocused(v); }
    @Override public void setHint(CharSequence v) { delegate.setHint(v); }
    @Override public void setHintIdEntry(String v) { delegate.setHintIdEntry(v); }
    @Override public void setHtmlInfo(HtmlInfo v) { delegate.setHtmlInfo(v); }
    @Override public void setId(int id,String pkg,String type,String entry) { delegate.setId(id,pkg,type,entry); }
    @Override public void setImportantForAutofill(int v) { delegate.setImportantForAutofill(v); }
    @Override public void setInputType(int v) { delegate.setInputType(v); }
    @Override public void setLocaleList(LocaleList v) { delegate.setLocaleList(v); }
    @Override public void setLongClickable(boolean v) { delegate.setLongClickable(v); }
    @Override public void setMaxTextEms(int v) { delegate.setMaxTextEms(v); }
    @Override public void setMaxTextLength(int v) { delegate.setMaxTextLength(v); }
    @Override public void setMinTextEms(int v) { delegate.setMinTextEms(v); }
    @Override public void setOpaque(boolean v) { delegate.setOpaque(v); }
    @Override public void setReceiveContentMimeTypes(String[] v) { delegate.setReceiveContentMimeTypes(v); }
    @Override public void setSelected(boolean v) { delegate.setSelected(v); }
    @Override public void setText(CharSequence v) { delegate.setText(v); }
    @Override public void setText(CharSequence v,int start,int end) { delegate.setText(v,start,end); }
    @Override public void setTextIdEntry(String v) { delegate.setTextIdEntry(v); }
    @Override public void setTextLines(int[] off,int[] baselines) { delegate.setTextLines(off,baselines); }
    @Override public void setTextStyle(float size,int fg,int bg,int style) { delegate.setTextStyle(size,fg,bg,style); }
    @Override public void setTransformation(Matrix v) { delegate.setTransformation(v); }
    @Override public void setVisibility(int v) { delegate.setVisibility(v); }
    @Override @TargetApi(35) public void clearCredentialManagerRequest() {
        if (Build.VERSION.SDK_INT >= 35) delegate.clearCredentialManagerRequest();
    }
    @Override @TargetApi(35) public GetCredentialRequest getPendingCredentialRequest() {
        return Build.VERSION.SDK_INT >= 35 ? delegate.getPendingCredentialRequest() : null;
    }
    @Override @TargetApi(35) public OutcomeReceiver<GetCredentialResponse,GetCredentialException> getPendingCredentialCallback() {
        return Build.VERSION.SDK_INT >= 35 ? delegate.getPendingCredentialCallback() : null;
    }
    @Override @TargetApi(35) public void setPendingCredentialRequest(GetCredentialRequest request,
            OutcomeReceiver<GetCredentialResponse,GetCredentialException> callback) {
        if (Build.VERSION.SDK_INT >= 35) delegate.setPendingCredentialRequest(request,callback);
    }
}
