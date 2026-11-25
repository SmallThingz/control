package dev.aicore.app.phone.qa;
import java.util.*;
public final class BrowserPreviewGuardControls {
    static int passed;
    static void yes(boolean value) {if(!value)throw new AssertionError("check "+passed);passed++;}
    static void no(Runnable r) {try {r.run();}catch(IllegalStateException e){passed++;return;}throw new AssertionError("expected reject "+passed);}
    static final String N="0123456789abcdef0123456789abcdef";
    static Map<String,Object> reference() {
        Map<String,Object> v=new HashMap<>();v.put("version","external-floating-fresh-v3");v.put("nonce",N);v.put("reference_sha256",N+N);
        v.put("content_width_px",1000);v.put("content_height_px",782);v.put("density_dpi",421);v.put("rotation",0);v.put("display_id",0);return v;
    }
    static void ref(Map<String,Object> v,String g) {ControlBrowserPreviewGuard.reference(ControlBrowserPreviewGuard.MODE,ControlBrowserPreviewGuard.CONTRACT,ControlBrowserPreviewGuard.SELECTION,g,v);}
    static ControlBrowserPreviewGuard.Owner owner(Object a) {
        ControlBrowserPreviewGuard.Owner o=new ControlBrowserPreviewGuard.Owner(N);o.create(a,17,true,true,true,N,true);o.resumed(a);return o;
    }
    public static void main(String[] args) {
        yes(ControlBrowserPreviewGuard.selection(ControlBrowserPreviewGuard.MODE,ControlBrowserPreviewGuard.CONTRACT,ControlBrowserPreviewGuard.SELECTION));
        yes(!ControlBrowserPreviewGuard.selection("major-ui-regression",ControlBrowserPreviewGuard.CONTRACT,ControlBrowserPreviewGuard.SELECTION));
        yes(!ControlBrowserPreviewGuard.selection(ControlBrowserPreviewGuard.MODE,ControlBrowserPreviewGuard.CONTRACT,ControlBrowserPreviewGuard.SELECTION.split("#")[0]));
        yes(!ControlBrowserPreviewGuard.selection(ControlBrowserPreviewGuard.MODE,"control-major-ui-regression-v1",ControlBrowserPreviewGuard.SELECTION));
        ref(reference(),"1000x782@0");passed++;
        for(String key:reference().keySet()) {Map<String,Object> v=reference();v.remove(key);no(()->ref(v,"1000x782@0"));}
        Map<String,Object> extra=reference();extra.put("url","https://elsewhere.invalid/");no(()->ref(extra,"1000x782@0"));
        for(Object bad:Arrays.asList("1000",1000.0,1000.0f,true,Long.MAX_VALUE,null)) {Map<String,Object> v=reference();v.put("content_width_px",bad);no(()->ref(v,"1000x782@0"));}
        for(String key:Arrays.asList("nonce","reference_sha256","version")) {Map<String,Object> v=reference();v.put(key,"wrong");no(()->ref(v,"1000x782@0"));}
        no(()->ref(reference(),"782x1000@0"));
        for(String key:Arrays.asList("density_dpi","rotation","display_id")) {Map<String,Object> v=reference();v.put(key,2);no(()->ref(v,"1000x782@0"));}
        for(int rot:new int[]{0,1,3}) {Map<String,Object> v=reference();v.put("content_width_px",1560);v.put("content_height_px",1220);v.put("density_dpi",464);v.put("rotation",rot);ref(v,"1560x1220@"+rot);passed++;}
        Object a=new Object();ControlBrowserPreviewGuard.Owner ok=owner(a);yes(ok.eligible(a));yes(!ok.eligible(new Object()));ok.beginCleanup();yes(!ok.eligible(a));
        int[] dispatch={0};yes(ok.requestClose(a,17,true,N,true,()->dispatch[0]++));yes(!ok.requestClose(a,17,true,N,true,()->dispatch[0]++));yes(dispatch[0]==1);ok.destroyed(a);yes(ok.snapshot().complete);
        no(()->ok.create(new Object(),18,true,true,true,N,true));yes(!ok.snapshot().complete && ok.snapshot().debt==1);
        for(int variant=0;variant<6;variant++) {
            final int v=variant;ControlBrowserPreviewGuard.Owner bad=new ControlBrowserPreviewGuard.Owner(N);
            no(()->bad.create(a,17,v!=0,v!=1,v!=2,v==3?"bad":N,v!=4 && v!=5));yes(!bad.owns(a));yes(bad.snapshot().poisoned && bad.snapshot().debt==1);
        }
        ControlBrowserPreviewGuard.Owner duplicate=owner(a);no(()->duplicate.create(new Object(),17,true,true,true,N,true));yes(duplicate.owns(a) && duplicate.snapshot().rejected==1);
        ControlBrowserPreviewGuard.Owner unknown=owner(a);unknown.beginCleanup();int[] unownedCalls={0};no(()->unknown.requestClose(new Object(),17,true,N,true,()->unownedCalls[0]++));yes(unownedCalls[0]==0);
        for(int v=0;v<4;v++){final int i=v;ControlBrowserPreviewGuard.Owner x=owner(a);x.beginCleanup();int[] calls={0};no(()->x.requestClose(a,i==0?18:17,i!=1,i==2?"bad":N,i!=3,()->calls[0]++));yes(calls[0]==0 && !x.snapshot().complete);}
        ControlBrowserPreviewGuard.Owner thrown=owner(a);thrown.beginCleanup();int[] calls={0};no(()->thrown.requestClose(a,17,true,N,true,()->{calls[0]++;throw new IllegalStateException("unknown dispatch");}));
        yes(!thrown.requestClose(a,17,true,N,true,()->calls[0]++));yes(calls[0]==1 && !thrown.snapshot().closeReturned && !thrown.snapshot().complete);
        ControlBrowserPreviewGuard.Owner lost=owner(a);no(()->lost.destroyed(a));yes(!lost.snapshot().complete);
        ControlBrowserPreviewGuard.Owner late=owner(a);late.beginCleanup();no(()->late.resumed(a));yes(late.snapshot().poisoned);
        ControlBrowserPreviewGuard.Owner empty=new ControlBrowserPreviewGuard.Owner(N);empty.beginCleanup();yes(!empty.snapshot().complete);
        System.out.println("PASS "+passed+" actual guard assertions; no Android/runtime/network");
    }
}
