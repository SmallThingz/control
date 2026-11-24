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
class FrozenLookup implements Lookup {
Activity activity;
FrozenLookup(Activity activity){this.activity=activity;}
    private static final String ID = "rc_tunnel_chatgpt_id", KEY = "rc_tunnel_chatgpt_key";
    private static final String APPLY = "rc_settings_apply", UNDO = "rc_settings_undo";
    private static final String[] THEMES = {"native_theme_system", "native_theme_light", "native_theme_dark"};
    private boolean home() { return find("rc_settings_title", false) != null && find("rc_home_start", false) != null; }
    private boolean emptySettings() {
        View id = find(ID, true), key = find(KEY, true), apply = find(APPLY, false);
        return id != null && key != null && apply != null && enabled(id) && enabled(key)
                && ((EditText) id).length() == 0 && ((EditText) key).length() == 0 && !enabled(apply)
                && find(UNDO, false) == null;
    }
    private String selectedTheme() {
        String selected = null;
        for (String label : THEMES) if (selected(label)) { check(selected == null, "Ambiguous theme selection"); selected = label; }
        check(selected != null, "No selected theme semantics");
        return selected;
    }
    private boolean selected(String label) {
        View view = find(label, false);
        if (view == null) return false;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        check(node != null, "Missing theme semantics");
        try { return node.isSelected(); } finally { node.recycle(); }
    }
    private View find(String resource, boolean editor) {
        int id = activity.getResources().getIdentifier(resource, "string", ControlQaContract.APP_PACKAGE);
        check(id != 0, "Actual app resource missing: " + resource);
        String label = activity.getString(id);
        List<View> matches = new ArrayList<>();
        findIn(activity.getWindow().getDecorView(), label, editor, matches);
        check(matches.size() <= 1, "Ambiguous semantic control: " + resource);
        return matches.isEmpty() ? null : matches.get(0);
    }
    private void findIn(View view, String label, boolean editor, List<View> matches) {
        if (!view.isAttachedToWindow() || !view.isShown()) return;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node != null) try {
            if (editor ? view instanceof EditText && same(label, node.getHintText())
                    : !(view instanceof EditText) && (node.isClickable() || view.isClickable())
                    && (same(label, node.getText()) || same(label, node.getContentDescription()))) matches.add(view);
        } finally { node.recycle(); }
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
            findIn(((ViewGroup) view).getChildAt(i), label, editor, matches);
    }
    private static boolean enabled(View view) {
        if (view == null) return false;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node == null) return false;
        try { return node.isEnabled(); } finally { node.recycle(); }
    }
    private static boolean same(String label, CharSequence value) { return value != null && label.contentEquals(value); }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
public boolean homeState(){return home();}
public boolean settingsState(){return emptySettings();}
public String themeState(){return selectedTheme();}
public View query(String resource,boolean editor){return find(resource, editor);}
public View direct(String resource,boolean editor){return find(resource,editor);}
public List<View> pair(String a,boolean ae,String b,boolean be){return Arrays.asList(find(a,ae),find(b,be));}
public boolean freshEnabled(View view){return enabled(view);}
}
class CandidateLookup implements Lookup {
Activity activity;
CandidateLookup(Activity activity){this.activity=activity;}
    private static final String ID = "rc_tunnel_chatgpt_id", KEY = "rc_tunnel_chatgpt_key";
    private static final String APPLY = "rc_settings_apply", UNDO = "rc_settings_undo";
    private static final String[] THEMES = {"native_theme_system", "native_theme_light", "native_theme_dark"};
    private boolean home() {
        SemanticSnapshot snapshot = new SemanticSnapshot();
        return snapshot.find("rc_settings_title", false) != null && snapshot.find("rc_home_start", false) != null;
    }
    private boolean emptySettings() {
        SemanticSnapshot snapshot = new SemanticSnapshot();
        View id = snapshot.find(ID, true), key = snapshot.find(KEY, true), apply = snapshot.find(APPLY, false);
        return id != null && key != null && apply != null && enabled(id) && enabled(key)
                && ((EditText) id).length() == 0 && ((EditText) key).length() == 0 && !enabled(apply)
                && snapshot.find(UNDO, false) == null;
    }
    private String selectedTheme() {
        SemanticSnapshot snapshot = new SemanticSnapshot();
        String selected = null;
        for (String label : THEMES) {
            View view = snapshot.find(label, false);
            if (view == null) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            check(node != null, "Missing theme semantics");
            boolean current;
            try { current = node.isSelected(); } finally { node.recycle(); }
            if (current) { check(selected == null, "Ambiguous theme selection"); selected = label; }
        }
        check(selected != null, "No selected theme semantics");
        return selected;
    }
    private boolean selected(String label) {
        View view = find(label, false);
        if (view == null) return false;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        check(node != null, "Missing theme semantics");
        try { return node.isSelected(); } finally { node.recycle(); }
    }
    private View find(String resource, boolean editor) {
        int id = activity.getResources().getIdentifier(resource, "string", ControlQaContract.APP_PACKAGE);
        check(id != 0, "Actual app resource missing: " + resource);
        String label = activity.getString(id);
        List<View> matches = new ArrayList<>();
        findIn(activity.getWindow().getDecorView(), label, editor, matches);
        check(matches.size() <= 1, "Ambiguous semantic control: " + resource);
        return matches.isEmpty() ? null : matches.get(0);
    }
    private void findIn(View view, String label, boolean editor, List<View> matches) {
        if (!view.isAttachedToWindow() || !view.isShown()) return;
        // An impossible View type cannot match, but its children still must be searched.
        if (editor == (view instanceof EditText)) {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null) try {
                if (editor ? view instanceof EditText && same(label, node.getHintText())
                        : !(view instanceof EditText) && (node.isClickable() || view.isClickable())
                        && (same(label, node.getText()) || same(label, node.getContentDescription()))) matches.add(view);
            } finally { node.recycle(); }
        }
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
            findIn(((ViewGroup) view).getChildAt(i), label, editor, matches);
    }
    /** One read-only main-turn predicate only; never retained across an action, draw or poll. */
    private final class SemanticSnapshot {
        private List<SemanticNode> nodes;

        View find(String resource, boolean editor) {
            // Resolve and validate only the query actually reached by the original predicate.
            int id = activity.getResources().getIdentifier(resource, "string", ControlQaContract.APP_PACKAGE);
            check(id != 0, "Actual app resource missing: " + resource);
            String label = activity.getString(id);
            if (nodes == null) {
                nodes = new ArrayList<>();
                collect(activity.getWindow().getDecorView());
            }
            View found = null;
            for (SemanticNode node : nodes) {
                if (editor ? node.view instanceof EditText && same(label, node.hint)
                        : !(node.view instanceof EditText) && node.clickable
                        && (same(label, node.text) || same(label, node.description))) {
                    check(found == null, "Ambiguous semantic control: " + resource);
                    found = node.view;
                }
            }
            return found;
        }

        private void collect(View view) {
            if (!view.isAttachedToWindow() || !view.isShown()) return;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) return;
            if (node != null) try { nodes.add(new SemanticNode(view, node)); }
            finally { node.recycle(); }
            // Null semantics do not hide descendants; no visible-rect or clickability pruning.
            if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
                collect(((ViewGroup) view).getChildAt(i));
        }
    }

    private static final class SemanticNode {
        final View view;
        final String hint, text, description;
        final boolean clickable;
        SemanticNode(View view, AccessibilityNodeInfo node) {
            this.view = view;
            boolean editor = view instanceof EditText;
            hint = editor ? copy(node.getHintText()) : null;
            clickable = !editor && (node.isClickable() || view.isClickable());
            text = clickable ? copy(node.getText()) : null;
            description = clickable ? copy(node.getContentDescription()) : null;
        }
        private static String copy(CharSequence value) { return value == null ? null : value.toString(); }
    }

    private static boolean enabled(View view) {
        if (view == null) return false;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node == null) return false;
        try { return node.isEnabled(); } finally { node.recycle(); }
    }
    private static boolean same(String label, CharSequence value) { return value != null && label.contentEquals(value); }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
public boolean homeState(){return home();}
public boolean settingsState(){return emptySettings();}
public String themeState(){return selectedTheme();}
public View query(String resource,boolean editor){return new SemanticSnapshot().find(resource, editor);}
public View direct(String resource,boolean editor){return find(resource,editor);}
public List<View> pair(String a,boolean ae,String b,boolean be){SemanticSnapshot snapshot=new SemanticSnapshot(); return Arrays.asList(snapshot.find(a,ae),snapshot.find(b,be));}
public boolean freshEnabled(View view){return enabled(view);}
}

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
