package dev.aicore.app.phone.qa;

import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Map;

/** One temporary QA configuration, never overwrites an existing Cloudflare configuration. */
final class ControlCloudflareGuard {
    static final String MODE="cloudflare-temporary-ui";
    static final String CONTRACT="control-cloudflare-temporary-ui-v1";
    static final String SELECTION="dev.aicore.app.phone.qa.ControlPhysicalCloudflareTest#normalSettingsStartOAuthAndStop";
    static final String ORIGIN="https://control-android-qa-20261125.sanyambrar.com";
    static boolean selection(String mode,String contract,String selection) {
        return MODE.equals(mode)&&CONTRACT.equals(contract)&&SELECTION.equals(selection);
    }
    static ControlBrowserPreviewGuard.Reference reference(String mode,String contract,String selection,String geometry,Map<String,Object> values) {
        need(selection(mode,contract,selection),"CF_SELECTION");
        // Reuse only the existing geometric validator, after exact Cloudflare tuple admission.
        return ControlBrowserPreviewGuard.reference(ControlBrowserPreviewGuard.MODE,ControlBrowserPreviewGuard.CONTRACT,
                ControlBrowserPreviewGuard.SELECTION,geometry,values);
    }
    static String directory(String nonce) {
        need(nonce!=null&&nonce.matches("[0-9a-f]{32}"),"CF_NONCE");
        return "/data/local/tmp/control-cloudflare-physical-"+nonce;
    }
    static boolean connector(byte[] bytes) {
        if(bytes==null||bytes.length<16||bytes.length>8192)return false;
        return new String(bytes,StandardCharsets.US_ASCII).matches("[A-Za-z0-9+/_-]{16,8190}={0,2}");
    }
    static String completion(byte[] bytes,String nonce) {
        directory(nonce);
        String text=new String(bytes,StandardCharsets.US_ASCII);
        if(text.equals(nonce+"\nSUCCESS\n"))return "SUCCESS";
        if(text.equals(nonce+"\nABORT\n"))return "ABORT";
        throw new IllegalStateException("CF_COMPLETION_FORMAT");
    }
    enum Mutation { READ_CONNECTOR, WRITE_OWNER, SETTINGS, PROVIDER, SET_CONNECTOR, SET_ORIGIN, SET_OWNER, APPLY, START, STOP }
    static final class Once {
        private final EnumSet<Mutation> issued=EnumSet.noneOf(Mutation.class);
        synchronized void issue(Mutation operation) {need(issued.add(operation),"CF_NO_REPLAY");}
        synchronized boolean issued(Mutation operation) {return issued.contains(operation);}
    }
    static void parent(String descriptor) {
        need(descriptor!=null&&descriptor.matches("2000:700:[1-9][0-9]*:directory:[0-9]+:[1-9][0-9]*"),"CF_PRIVATE_PARENT");
    }
    static void file(String descriptor) {
        need(descriptor!=null&&descriptor.matches("2000:600:1:regular file:[0-9]+:[1-9][0-9]*"),"CF_PRIVATE_FILE");
    }
    static void need(boolean condition,String code) {if(!condition)throw new IllegalStateException(code);}
}
