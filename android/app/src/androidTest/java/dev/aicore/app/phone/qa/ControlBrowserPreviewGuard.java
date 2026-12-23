package dev.aicore.app.phone.qa;

import java.util.Map;
import java.util.HashSet;
import java.util.Arrays;

/** Exact opt-in network case; no generic URL, count, deadline or lifecycle preset. */
final class ControlBrowserPreviewGuard {
    static final String MODE = "browser-public-preview";
    static final String CONTRACT = "control-browser-public-preview-v1";
    static final String SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalBrowserPreviewTest"
            + "#publicExamplePageProducesVisibleTabBitmap";
    static final String PAGE = "https://example.com/";
    static boolean selection(String mode, String contract, String method) {
        return MODE.equals(mode) && CONTRACT.equals(contract) && SELECTION.equals(method);
    }
    static Reference reference(String mode, String contract, String method, String geometry, Map<String,Object> v) {
        need(selection(mode, contract, method), "Exact verified Browser selection required");
        need(v != null && v.keySet().equals(new HashSet<>(Arrays.asList("version", "nonce", "reference_sha256",
                "content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"))), "Reference keys");
        need("external-floating-fresh-v3".equals(v.get("version")), "Reference version");
        String nonce = text(v, "nonce", "[0-9a-f]{32}"), sha = text(v, "reference_sha256", "[0-9a-f]{64}");
        int w = integer(v,"content_width_px"), h = integer(v,"content_height_px"), d = integer(v,"density_dpi"), r = integer(v,"rotation");
        need(integer(v,"display_id") == 0 && ((w == 1000 && h == 782 && d == 421 && r == 0)
                || (w == 1560 && h == 1220 && d == 464 && (r == 0 || r == 1 || r == 3))), "Exact qualified wide/short tuple");
        need((w+"x"+h+"@"+r).equals(geometry), "Geometry/reference mismatch");
        return new Reference(nonce,sha,w,h,d,r);
    }
    static final class Reference {
        final String nonce, sha; final int width,height,density,rotation;
        Reference(String n,String s,int w,int h,int d,int r) {nonce=n;sha=s;width=w;height=h;density=d;rotation=r;}
    }
    private static int integer(Map<String,Object> v,String key) {
        Object n=v.get(key); need((n instanceof Integer || n instanceof Long) && ((Number)n).longValue()>=Integer.MIN_VALUE
                && ((Number)n).longValue()<=Integer.MAX_VALUE,"Exact integer "+key); return ((Number)n).intValue();
    }
    private static String text(Map<String,Object> v,String key,String regex) {
        Object n=v.get(key);need(n instanceof String && ((String)n).matches(regex),"Exact text "+key);return (String)n;
    }
    /** Identity ledger: unknown objects are never cleanup authority. All methods are synchronized. */
    static final class Owner {
        private Object owner; private int task=-1;
        private final String nonce;
        private boolean cleanup, poisoned, ready, destroyed, closeRequested, closeReturned;
        private int rejected, debt;
        Owner(String nonce) { need(nonce != null && nonce.matches("[0-9a-f]{32}"),"Nonce");this.nonce=nonce; }
        synchronized void create(Object value,int taskId,boolean freshRoot,boolean armed,boolean flags,String supplied,boolean component) {
            if (cleanup || owner != null || !freshRoot || !armed || !flags || !component || !nonce.equals(supplied) || value==null || taskId<0) {
                rejected++;debt++;poisoned=true;throw new IllegalStateException("Unknown/duplicate/late Browser creation");
            }
            owner=value;task=taskId;
        }
        synchronized boolean owns(Object value) {return owner!=null && owner==value;}
        synchronized void resumed(Object value) {needLive(value);ready=true;}
        synchronized boolean eligible(Object value) {return owns(value) && !cleanup && !poisoned && !destroyed && ready;}
        synchronized void destroyed(Object value) {
            if (!owns(value) || destroyed) {poisoned=true;debt++;throw new IllegalStateException("Unknown/duplicate destruction");}
            destroyed=true;
            if (!cleanup || !closeRequested) {poisoned=true;throw new IllegalStateException("Unexpected Browser destruction");}
        }
        synchronized void poison() {poisoned=true;}
        synchronized void beginCleanup() {cleanup=true;}
        synchronized boolean requestClose(Object value,int taskId,boolean freshRoot,String supplied,boolean component,Runnable dispatch) {
            if (!owns(value) || taskId!=task || !freshRoot || !component || !nonce.equals(supplied)) {
                poisoned=true;debt++;throw new IllegalStateException("Browser cleanup identity mismatch");
            }
            if (closeRequested || destroyed) return false;
            need(cleanup,"Cleanup not begun");closeRequested=true; // write-ahead: throwing/unknown dispatch is never repeated
            try {dispatch.run();closeReturned=true;} catch (RuntimeException|Error failure) {poisoned=true;throw failure;}
            return true;
        }
        private void needLive(Object value) {
            if (!owns(value) || cleanup || destroyed || poisoned) {poisoned=true;throw new IllegalStateException("Browser owner not live");}
        }
        synchronized Snapshot snapshot() {return new Snapshot(owner!=null,task,ready,destroyed,cleanup,poisoned,closeRequested,closeReturned,rejected,debt);}
    }
    static final class Snapshot {
        final boolean owned,ready,destroyed,cleanup,poisoned,closeRequested,closeReturned,complete;
        final int task,rejected,debt;
        Snapshot(boolean o,int t,boolean r,boolean d,boolean c,boolean p,boolean q,boolean ret,int reject,int debt) {
            owned=o;task=t;ready=r;destroyed=d;cleanup=c;poisoned=p;closeRequested=q;closeReturned=ret;rejected=reject;this.debt=debt;
            complete=o&&r&&d&&c&&!p&&q&&ret&&reject==0&&debt==0;
        }
    }
    private static void need(boolean condition,String message) {if(!condition)throw new IllegalStateException(message);}
}
