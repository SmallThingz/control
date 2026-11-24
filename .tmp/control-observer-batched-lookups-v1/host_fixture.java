// Host API doubles only. Actual baseline/candidate lookup method bodies are inserted by the runner.
import java.util.*;
import java.util.function.*;

interface Lookup {
    boolean homeState(); boolean settingsState(); String themeState();
    View query(String name, boolean editor); View direct(String name, boolean editor);
    List<View> pair(String a, boolean ae, String b, boolean be);
    boolean freshEnabled(View view);
}
class ControlQaContract { static final String APP_PACKAGE="app.smallthingz.control.uiqa.cloud"; }
class Data {
    CharSequence text, description, hint;
    boolean clickable, enabled=true, selected, visible=true, actionClick, editable;
    String throwField, className;
    Data copy() {
        Data d=new Data();d.text=text;d.description=description;d.hint=hint;d.clickable=clickable;
        d.enabled=enabled;d.selected=selected;d.visible=visible;d.throwField=throwField;return d;
    }
}
class AccessibilityNodeInfo {
    final Data data; final View owner; boolean recycled;
    AccessibilityNodeInfo(View owner,Data data) {this.owner=owner;this.data=data.copy();owner.issued.add(this);}
    void field(String key) {if(key.equals(data.throwField))throw new IllegalStateException("getter:"+key);}
    CharSequence getText(){field("text");return data.text;}
    CharSequence getContentDescription(){field("description");return data.description;}
    CharSequence getHintText(){field("hint");return data.hint;}
    boolean isClickable(){return data.clickable;} boolean isEnabled(){return data.enabled;}
    boolean isSelected(){return data.selected;} boolean isVisibleToUser(){return data.visible;}
    void recycle(){if(recycled)throw new AssertionError("double recycle");recycled=true;owner.recycles++;}
}
class View {
    static List<View> registry;
    final String name; Data data=new Data(); boolean shown=true,attached=true,clickable,globalRect=true;
    int creates,recycles,labelFor,id; String className;
    final List<AccessibilityNodeInfo> issued=new ArrayList<>();
    IntFunction<Data> provider;
    View(String name){this.name=name;registry.add(this);}
    boolean isAttachedToWindow(){return attached;} boolean isShown(){return shown;}
    boolean isClickable(){return clickable;}
    AccessibilityNodeInfo createAccessibilityNodeInfo(){
        creates++;Data d=provider==null?data:provider.apply(creates);
        return d==null?null:new AccessibilityNodeInfo(this,d);
    }
    public String toString(){return name;}
}
class ViewGroup extends View {
    final List<View> children=new ArrayList<>();
    ViewGroup(String n){super(n);} int getChildCount(){return children.size();}
    View getChildAt(int i){return children.get(i);} void add(View v){children.add(v);}
}
class EditText extends View {String contents="";EditText(String n){super(n);}int length(){return contents.length();}}
class Resources {
    final LinkedHashMap<String,String> labels=new LinkedHashMap<>();
    final List<String> log=new ArrayList<>();
    int getIdentifier(String name,String type,String pkg){
        if(!"string".equals(type)||!ControlQaContract.APP_PACKAGE.equals(pkg))throw new AssertionError("resource scope");
        log.add(name);int i=1;for(String key:labels.keySet()){if(key.equals(name))return i;i++;}return 0;
    }
    String getString(int id){return new ArrayList<>(labels.values()).get(id-1);}
}
class Window {View decor;View getDecorView(){return decor;}}
class Activity {
    final Resources resources=new Resources();final Window window=new Window();
    Resources getResources(){return resources;}String getString(int id){return resources.getString(id);}
    Window getWindow(){return window;}
}
class Fixture {
    final Activity activity=new Activity();final ViewGroup root;final List<View> all;
    Fixture(){
        View.registry=new ArrayList<>();root=new ViewGroup("root");all=View.registry;activity.window.decor=root;
        String[] keys={"rc_settings_title","rc_home_start","rc_tunnel_chatgpt_id","rc_tunnel_chatgpt_key",
            "rc_settings_apply","rc_settings_undo","native_theme_system","native_theme_light","native_theme_dark",
            "apply","account","actionA","actionB"};
        for(String k:keys)activity.resources.labels.put(k,k);
        activity.resources.labels.put("apply","Apply");activity.resources.labels.put("account","Account");
        activity.resources.labels.put("actionA","Apply");activity.resources.labels.put("actionB","Apply");
    }
    View button(String name,String resource){View v=new View(name);v.data.text=label(resource);v.data.clickable=true;root.add(v);return v;}
    EditText editor(String name,String resource){EditText v=new EditText(name);v.data.hint=label(resource);root.add(v);return v;}
    String label(String r){return activity.resources.labels.get(r);}
    View named(String n){return all.stream().filter(v->v.name.equals(n)).findFirst().orElseThrow();}
    int creates(){return all.stream().mapToInt(v->v.creates).sum();}
    void recycled(){for(View v:all)for(AccessibilityNodeInfo n:v.issued)if(!n.recycled)throw new AssertionError("leaked:"+v);}
}
// @@LOOKUP_CLASSES@@
public class LookupControls {
    static int passed,failed;static final List<String> notes=new ArrayList<>();
    interface Query {Object run(Lookup l,Fixture f);}
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static String outcome(Query q,Lookup l,Fixture f){
        try{return String.valueOf(q.run(l,f));}
        catch(Throwable t){return t.getClass().getSimpleName()+":"+t.getMessage();}
    }
    static void test(String name,Runnable r){
        try{r.run();passed++;System.out.println("PASS "+name);}
        catch(Throwable t){failed++;System.out.println("FAIL "+name+" "+t);}
    }
    static void differential(String name,String expected,Supplier<Fixture> setup,Query query){
        test(name,()->{
            Fixture a=setup.get();String old=outcome(query,new FrozenLookup(a.activity),a);a.recycled();
            Fixture b=setup.get();String fresh=outcome(query,new CandidateLookup(b.activity),b);b.recycled();
            check(expected.equals(old),"frozen expected "+expected+" got "+old);
            check(old.equals(fresh),"candidate expected "+old+" got "+fresh);
            check(a.activity.resources.log.equals(b.activity.resources.log),"query order changed");
        });
    }
    static Query query(String r,boolean editor){return (l,f)->l.query(r,editor);}
    static Fixture settings(){Fixture f=new Fixture();f.editor("id","rc_tunnel_chatgpt_id");f.editor("key","rc_tunnel_chatgpt_key");f.button("apply","rc_settings_apply").data.enabled=false;return f;}
    static Fixture home(){Fixture f=new Fixture();f.button("settings","rc_settings_title");f.button("start","rc_home_start");return f;}
    static Fixture themes(){Fixture f=new Fixture();f.button("system","native_theme_system");f.button("light","native_theme_light");f.button("dark","native_theme_dark");f.named("system").data.selected=true;return f;}
    static String ambiguity(String r){return "AssertionError:Ambiguous semantic control: "+r;}
    static String missing(String r){return "AssertionError:Actual app resource missing: "+r;}
    public static void main(String[] args) {
        differential("M01 node-clickable","v",()->{Fixture f=new Fixture();f.button("v","apply");return f;},query("apply",false));
        differential("M02 view-clickable-description","v",()->{Fixture f=new Fixture();View v=f.button("v","apply");v.data.clickable=false;v.clickable=true;v.data.text=null;v.data.description="Apply";return f;},query("apply",false));
        differential("M03 action-list-is-not-clickability","null",()->{Fixture f=new Fixture();View v=f.button("v","apply");v.data.clickable=false;v.data.actionClick=true;return f;},query("apply",false));
        differential("M04 no-clickable-parent-fallback","null",()->{Fixture f=new Fixture();f.root.clickable=true;f.button("v","apply").data.clickable=false;return f;},query("apply",false));
        differential("M05 description-fallback","v",()->{Fixture f=new Fixture();View v=f.button("v","apply");v.data.text="Other";v.data.description="Apply";return f;},query("apply",false));
        differential("M06 text-plus-description-counts-once","v",()->{Fixture f=new Fixture();f.button("v","apply").data.description="Apply";return f;},query("apply",false));
        differential("M07 deep-duplicate",ambiguity("apply"),()->{Fixture f=new Fixture();f.button("v1","apply");View v=f.button("v2","apply");f.root.children.remove(v);ViewGroup g=new ViewGroup("branch");g.add(v);f.root.add(g);return f;},query("apply",false));
        for(String text:new String[]{"apply","Apply now","Apply "})
            differential("M08 exact-text-"+text,"null",()->{Fixture f=new Fixture();f.button("v","apply").data.text=text;return f;},query("apply",false));
        differential("M08 CharSequence-content","v",()->{Fixture f=new Fixture();f.button("v","apply").data.text=new StringBuilder("Apply");return f;},query("apply",false));
        differential("M09 aliased-resource-labels","[v, v]",()->{Fixture f=new Fixture();f.button("v","apply");return f;},(l,f)->l.pair("actionA",false,"actionB",false));
        differential("M10 first-missing-resource-zero-nodes",missing("missing"),Fixture::new,(l,f)->{try{return l.query("missing",false);}finally{check(f.creates()==0,"nodes before resource error");}});
        differential("E01 actual-editor-hint","e",()->{Fixture f=new Fixture();EditText e=f.editor("e","account");e.data.text="value";e.data.enabled=false;return f;},query("account",true));
        differential("E02 no-editor-text-fallback","null",()->{Fixture f=new Fixture();EditText e=f.editor("e","account");e.data.hint="Other";e.data.text="Account";e.data.description="Account";return f;},query("account",true));
        differential("E03 no-accessibility-class-fallback","null",()->{Fixture f=new Fixture();View v=f.button("v","apply");v.data.hint="Account";v.className="android.widget.EditText";v.data.editable=true;return f;},query("account",true));
        differential("E04 no-labelFor-fallback","null",()->{Fixture f=new Fixture();View v=f.button("label","account");EditText e=f.editor("e","account");e.data.hint=null;v.labelFor=7;e.id=7;return f;},query("account",true));
        differential("E05 same-label-editor-discrimination","[e, v]",()->{Fixture f=new Fixture();EditText e=f.editor("e","account");e.data.text="Account";e.data.clickable=true;f.button("v","account");return f;},(l,f)->l.pair("account",true,"account",false));
        differential("E06 duplicate-editors",ambiguity("account"),()->{Fixture f=new Fixture();f.editor("e1","account");f.editor("e2","account").data.enabled=false;return f;},query("account",true));
        differential("V01 hidden-detached-ancestor-prunes","null",()->{Fixture f=new Fixture();ViewGroup a=new ViewGroup("hidden"),b=new ViewGroup("detached");a.shown=false;b.attached=false;View x=f.button("x","apply"),y=f.button("y","apply");f.root.children.clear();a.add(x);b.add(y);f.root.add(a);f.root.add(b);return f;},query("apply",false));
        differential("V02 null-parent-still-descends","v",()->{Fixture f=new Fixture();f.root.provider=n->null;f.button("v","apply");return f;},query("apply",false));
        differential("V03 offscreen-not-pruned","v",()->{Fixture f=new Fixture();View v=f.button("v","apply");v.data.visible=false;v.globalRect=false;return f;},query("apply",false));
        differential("P01 home-shortcircuit-missing-resource","false",()->{Fixture f=new Fixture();f.activity.resources.labels.remove("rc_home_start");return f;},(l,f)->l.homeState());
        differential("P01 home-shortcircuit-ambiguity","false",()->{Fixture f=new Fixture();f.button("a","rc_home_start");f.button("b","rc_home_start");return f;},(l,f)->l.homeState());
        differential("P02 reached-home-ambiguity",ambiguity("rc_home_start"),()->{Fixture f=home();f.button("duplicate","rc_home_start");return f;},(l,f)->l.homeState());
        differential("P03 eager-key-ambiguity-despite-missing-id",ambiguity("rc_tunnel_chatgpt_key"),()->{Fixture f=new Fixture();f.editor("a","rc_tunnel_chatgpt_key");f.editor("b","rc_tunnel_chatgpt_key");return f;},(l,f)->l.settingsState());
        differential("P03 eager-apply-resource-despite-missing-id",missing("rc_settings_apply"),()->{Fixture f=new Fixture();f.activity.resources.labels.remove("rc_settings_apply");return f;},(l,f)->l.settingsState());
        differential("P04 unused-undo-ambiguity","false",()->{Fixture f=settings();((EditText)f.named("id")).contents="x";f.button("a","rc_settings_undo");f.button("b","rc_settings_undo");return f;},(l,f)->l.settingsState());
        differential("P05 empty-settings-ready","true",LookupControls::settings,(l,f)->l.settingsState());
        differential("P05 missing-required-apply","false",()->{Fixture f=settings();f.root.children.remove(f.named("apply"));return f;},(l,f)->l.settingsState());
        for(String reason:new String[]{"id-disabled","key-disabled","id-nonempty","key-nonempty","apply-enabled","undo"})
            differential("P05 false-"+reason,"false",()->{Fixture f=settings();switch(reason){case "id-disabled":f.named("id").data.enabled=false;break;case "key-disabled":f.named("key").data.enabled=false;break;case "id-nonempty":((EditText)f.named("id")).contents="x";break;case "key-nonempty":((EditText)f.named("key")).contents="x";break;case "apply-enabled":f.named("apply").data.enabled=true;break;default:f.button("undo","rc_settings_undo");}return f;},(l,f)->l.settingsState());
        differential("P05 reached-undo-ambiguity",ambiguity("rc_settings_undo"),()->{Fixture f=settings();f.button("a","rc_settings_undo");f.button("b","rc_settings_undo");return f;},(l,f)->l.settingsState());
        differential("P06 selected-theme","native_theme_system",LookupControls::themes,(l,f)->l.themeState());
        differential("P06 no-selected-theme","AssertionError:No selected theme semantics",()->{Fixture f=themes();f.named("system").data.selected=false;return f;},(l,f)->l.themeState());
        differential("P06 two-selected-stop-before-missing-third","AssertionError:Ambiguous theme selection",()->{Fixture f=themes();f.named("light").data.selected=true;f.activity.resources.labels.remove("native_theme_dark");return f;},(l,f)->l.themeState());
        differential("P06 duplicate-theme",ambiguity("native_theme_system"),()->{Fixture f=themes();f.button("second","native_theme_system");return f;},(l,f)->l.themeState());
        differential("B01 intentional-second-theme-node-null","AssertionError:Missing theme semantics",()->{Fixture f=themes();View v=f.named("system");v.provider=n->n==2?null:v.data;return f;},(l,f)->l.themeState());
        differential("D01 enabled-fresh-between-predicates","false,true",()->{Fixture f=settings();f.named("id").data.enabled=false;return f;},(l,f)->{boolean a=l.settingsState();f.named("id").data.enabled=true;return a+","+l.settingsState();});
        differential("D02 matches-duplicates-replacement-hidden","v|"+ambiguity("apply")+"|replacement|null",()->{Fixture f=new Fixture();f.button("v","apply");return f;},(l,f)->{
            String a=String.valueOf(l.query("apply",false));View v=f.button("replacement","apply");
            String b=outcome(query("apply",false),l,f);f.root.children.remove(f.named("v"));
            String c=String.valueOf(l.query("apply",false));v.shown=false;return a+"|"+b+"|"+c+"|"+l.query("apply",false);});
        differential("D03 edit-undo-between-state-calls","true,false,true",LookupControls::settings,(l,f)->{boolean a=l.settingsState();EditText e=(EditText)f.named("id");e.contents="x";f.named("apply").data.enabled=true;View u=f.button("undo","rc_settings_undo");boolean b=l.settingsState();e.contents="";f.named("apply").data.enabled=false;u.shown=false;return a+","+b+","+l.settingsState();});
        differential("D04 same-views-theme-changes","native_theme_system,native_theme_dark,native_theme_system",LookupControls::themes,(l,f)->{String a=l.themeState();f.named("system").data.selected=false;f.named("dark").data.selected=true;String b=l.themeState();f.named("dark").data.selected=false;f.named("system").data.selected=true;return a+","+b+","+l.themeState();});
        differential("A01 fresh-enabled-read-after-state-lookup","false",()->{Fixture f=new Fixture();f.button("v","apply");return f;},(l,f)->{View v=l.query("apply",false);v.data.enabled=false;return l.freshEnabled(v);});
        differential("R01 getter-error-recycles","IllegalStateException:getter:text",()->{Fixture f=new Fixture();f.button("v","apply").data.throwField="text";return f;},query("apply",false));
        differential("R03 creation-error-propagates","IllegalStateException:node-create",()->{Fixture f=new Fixture();f.root.provider=n->{throw new IllegalStateException("node-create");};f.button("v","apply");return f;},query("apply",false));
        test("R02 one-collection-plus-fresh-read-bounds",()->{
            Fixture h=home();Lookup l=new CandidateLookup(h.activity);check(l.homeState()&&h.creates()==3,"home expected N=3");h.recycled();
            Fixture s=settings();l=new CandidateLookup(s.activity);check(l.settingsState()&&s.creates()==7,"settings expected N=4 +3 fresh");s.recycled();
            Fixture t=themes();l=new CandidateLookup(t.activity);check(l.themeState().equals("native_theme_system")&&t.creates()==7,"themes expected N=4 +3 fresh");t.recycled();
            Fixture old=home();check(new FrozenLookup(old.activity).homeState()&&old.creates()==6,"frozen home 2N");old.recycled();
            old=settings();check(new FrozenLookup(old.activity).settingsState()&&old.creates()==19,"frozen settings 4N+3");old.recycled();
            old=themes();check(new FrozenLookup(old.activity).themeState().equals("native_theme_system")&&old.creates()==15,"frozen themes 3N+3");old.recycled();
        });
        test("T01 standalone-type-pruning-preserves-descendants",()->{
            Fixture f=settings();ViewGroup g=new ViewGroup("group");f.root.children.remove(f.named("id"));g.add(f.named("id"));f.root.add(g);
            Lookup l=new CandidateLookup(f.activity);check(l.direct("rc_tunnel_chatgpt_id",true)==f.named("id"),"editor descendant");
            check(f.root.creates==0&&g.creates==0&&f.named("apply").creates==0&&f.named("id").creates==1&&f.named("key").creates==1,"only actual editors create nodes");f.recycled();
            f=settings();l=new CandidateLookup(f.activity);check(l.direct("rc_settings_apply",false)==f.named("apply"),"action");
            check(f.named("id").creates==0&&f.named("key").creates==0&&f.root.creates==1&&f.named("apply").creates==1,"only noneditors create nodes");f.recycled();
        });
        System.out.println("RESULT passed="+passed+" failed="+failed);
        if(failed!=0)System.exit(1);
    }
}
