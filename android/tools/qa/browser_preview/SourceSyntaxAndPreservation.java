import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.nio.file.*;
import java.util.*;

/** Parse only: no Android attribution, bytecode generation or claim of Android compilation. */
public final class SourceSyntaxAndPreservation {
    static Map<String,String> methods(Path file) throws Exception {
        JavaCompiler compiler=ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics=new DiagnosticCollector<>();
        Map<String,String> result=new LinkedHashMap<>();
        try(StandardJavaFileManager fm=compiler.getStandardFileManager(diagnostics,null,null)) {
            JavacTask task=(JavacTask)compiler.getTask(null,fm,diagnostics,Arrays.asList("-proc:none"),null,fm.getJavaFileObjects(file.toFile()));
            for(CompilationUnitTree unit:task.parse()) new TreeScanner<Void,String>() {
                @Override public Void visitClass(ClassTree node,String path) {return super.visitClass(node,(path==null?"":path+".")+node.getSimpleName());}
                @Override public Void visitMethod(MethodTree node,String path) {
                    String key=path+"#"+node.getName()+"("+node.getParameters().toString()+")";
                    if(result.put(key,node.toString())!=null)throw new AssertionError("duplicate key "+key);
                    return super.visitMethod(node,path);
                }
            }.scan(unit,null);
            for(Diagnostic<?> d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)throw new AssertionError(d.toString());
        }
        return result;
    }
    public static void main(String[] args) throws Exception {
        Path base=Path.of(args[0]),current=Path.of(args[1]);int preserved=0,changed=0;
        Set<String> allowed=new HashSet<>(Arrays.asList("verify","onCreate","callActivityOnCreate","callActivityOnResume","callActivityOnDestroy","startActivitySync","readyActivity","phase","finishOwnedActivities","finish"));
        for(String file:Arrays.asList("ControlPhysicalContract.java","ControlPhysicalRunner.java")) {
            Map<String,String> old=methods(base.resolve(file)), now=methods(current.resolve(file));
            for(Map.Entry<String,String> e:old.entrySet()) {
                if(!now.containsKey(e.getKey()))throw new AssertionError("Removed method "+e.getKey());
                if(e.getValue().equals(now.get(e.getKey())))preserved++;
                else {String name=e.getKey().split("#",2)[1].split("\\(",2)[0];if(!allowed.contains(name))throw new AssertionError("Unexpected existing method change "+e.getKey());changed++;System.out.println("NEW_MODE_ROUTING_DELTA "+e.getKey());}
            }
        }
        for(String file:Arrays.asList("ControlBrowserPreviewGuard.java","ControlPhysicalBrowserPreviewTest.java")) methods(current.resolve(file));
        System.out.println("PASS parse-only4sources existing_methods_exact="+preserved+" explicit_routing_methods="+changed+"; no Android typecheck/runtime claim");
    }
}
