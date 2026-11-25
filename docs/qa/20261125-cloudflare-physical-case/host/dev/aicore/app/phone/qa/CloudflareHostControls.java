package dev.aicore.app.phone.qa;
import android.app.UiAutomation;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Only synthetic bytes; no real token, shell, socket, Android runtime or copied credentials. */
public final class CloudflareHostControls {
 static final String N="0123456789abcdef0123456789abcdef";
 static final String P="2000:700:2:directory:1:100";
 static final String F="2000:600:1:regular file:1:101";
 static final byte[] TOKEN=ascii("SyntheticFixtureToken0123456789");
 static final byte[] OWNER=ascii("abcdef0123456789".repeat(4));
 static int cases,assertions;
 static byte[] ascii(String s){return s.getBytes(StandardCharsets.US_ASCII);}
 static void need(boolean b){assertions++;if(!b)throw new AssertionError("CONTROL_ASSERTION");}
 static void reject(Runnable r){assertions++;try{r.run();}catch(IllegalStateException ok){return;}throw new AssertionError("NEGATIVE_ACCEPTED");}
 static void sanitized(Runnable r){assertions++;try{r.run();}catch(IllegalStateException e){need(e.getCause()==null);need(e.getMessage().equals("CF_PRIVATE_IO_UNKNOWN_NO_REPLAY"));return;}throw new AssertionError("UNKNOWN_ACCEPTED");}
 static void test(String name,Runnable r){r.run();cases++;System.out.println("PASS "+name);}
 static ControlCloudflarePrivateIo io(UiAutomation a){return new ControlCloudflarePrivateIo(a,N,new ControlCloudflareGuard.Once());}
 static String ok(String p,String f){return "CFIO_OK|"+p+"|"+f+"\n";}
 static void closed(UiAutomation a){for(var fs:a.descriptors)for(var f:fs)need(f.closed);}
 static Map<String,Object> ref(){return new HashMap<>(Map.of("version","external-floating-fresh-v3","nonce",N,"reference_sha256","a".repeat(64),"content_width_px",1000,"content_height_px",782,"density_dpi",421,"rotation",0,"display_id",0));}
 static void reference(Map<String,Object> v,String geometry){ControlCloudflareGuard.reference(ControlCloudflareGuard.MODE,ControlCloudflareGuard.CONTRACT,ControlCloudflareGuard.SELECTION,geometry,v);}
 public static void main(String[] args) {
 test("exact_selector_rejects_spliced_modes",()->{
  need(ControlCloudflareGuard.selection(ControlCloudflareGuard.MODE,ControlCloudflareGuard.CONTRACT,ControlCloudflareGuard.SELECTION));
  need(!ControlCloudflareGuard.selection("browser-public-preview",ControlCloudflareGuard.CONTRACT,ControlCloudflareGuard.SELECTION));
  need(!ControlCloudflareGuard.selection(ControlCloudflareGuard.MODE,"x",ControlCloudflareGuard.SELECTION));
  need(!ControlCloudflareGuard.selection(ControlCloudflareGuard.MODE,ControlCloudflareGuard.CONTRACT,ControlCloudflareGuard.SELECTION+",other"));
  reject(()->ControlCloudflareGuard.reference("browser-public-preview",ControlCloudflareGuard.CONTRACT,ControlCloudflareGuard.SELECTION,"1000x782@0",ref()));
 });
 test("exact_geometry_and_reference",()->{
  reference(ref(),"1000x782@0"); var v=ref();v.put("display_id",1);reject(()->reference(v,"1000x782@0"));
  var w=ref();w.put("content_height_px",783);reject(()->reference(w,"1000x783@0"));
  var x=ref();x.put("display_id",0.0);reject(()->reference(x,"1000x782@0"));
  var y=ref();y.put("extra",true);reject(()->reference(y,"1000x782@0"));
  reject(()->reference(ref(),"1560x1220@0"));
 });
 test("nonce_not_command_injection",()->{
  need(ControlCloudflareGuard.directory(N).endsWith(N));
  for(String n:new String[]{"",N+"'",N+"/x",N.toUpperCase(),N+"\n"})reject(()->ControlCloudflareGuard.directory(n));
 });
 test("connector_exact_bytes_not_trimmed",()->{
  need(ControlCloudflareGuard.connector(TOKEN));
  need(!ControlCloudflareGuard.connector(ascii("short")));
  need(!ControlCloudflareGuard.connector(ascii("SyntheticFixtureToken\n")));
  need(!ControlCloudflareGuard.connector(ascii(" SyntheticFixtureToken")));
  need(!ControlCloudflareGuard.connector(new byte[8193]));
  var high=TOKEN.clone();high[0]=(byte)255;need(!ControlCloudflareGuard.connector(high));
 });
 test("completion_nonce_and_fixed_status_only",()->{
  need(ControlCloudflareGuard.completion(ascii(N+"\nSUCCESS\n"),N).equals("SUCCESS"));
  need(ControlCloudflareGuard.completion(ascii(N+"\nABORT\n"),N).equals("ABORT"));
  for(String s:new String[]{N+"\nSUCCESS",N+"\nSUCCESS\nextra",N+"\nDONE\n","f".repeat(32)+"\nSUCCESS\n"})reject(()->ControlCloudflareGuard.completion(ascii(s),N));
 });
 test("all_mutations_write_ahead_once",()->{
  var once=new ControlCloudflareGuard.Once();for(var op:ControlCloudflareGuard.Mutation.values()){
   need(!once.issued(op));once.issue(op);need(once.issued(op));reject(()->once.issue(op));}
 });
 test("private_metadata_exact",()->{
  ControlCloudflareGuard.parent(P);ControlCloudflareGuard.file(F);
  for(String p:new String[]{P.replace(":700:",":770:"),P.replace("2000:","0:"),P.replace("directory","symbolic link"),"2000:700:2:directory:1:0"})reject(()->ControlCloudflareGuard.parent(p));
  for(String f:new String[]{F.replace(":600:",":640:"),F.replace(":1:regular",":2:regular"),F.replace("2000:","0:"),F.replace("regular file","symbolic link")})reject(()->ControlCloudflareGuard.file(f));
 });
 test("connector_descriptor_payload_never_command_or_stdin",()->{
  var a=new UiAutomation();a.add(TOKEN,ok(P,F));var x=io(a);need(Arrays.equals(x.readConnector(),TOKEN));
  need(a.writes.get(0).size()==0);String cmd=a.commands.get(0);need(!cmd.contains(new String(TOKEN,StandardCharsets.US_ASCII)));
  need(cmd.contains("connector.token")&&cmd.contains("exec 3<")&&cmd.contains("/proc/self/fd/3")&&cmd.contains("-le 8192"));
  reject(x::readConnector);need(a.commands.size()==1);closed(a);
 });
 test("owner_only_private_stdin_exclusive_fixed_output",()->{
  var a=new UiAutomation();a.add(new byte[0],ok(P,F));var x=io(a);x.writeOwner(OWNER);
  need(Arrays.equals(a.writes.get(0).toByteArray(),OWNER));String cmd=a.commands.get(0);
  need(!cmd.contains(new String(OWNER,StandardCharsets.US_ASCII)));need(cmd.contains("owner.key")&&cmd.contains("set -C")&&cmd.contains("umask 077")&&cmd.contains("sync -f"));
  reject(()->x.writeOwner(OWNER));need(a.commands.size()==1);closed(a);
 });
 test("invalid_owner_never_dispatches",()->{var a=new UiAutomation();var x=io(a);reject(()->x.writeOwner(ascii("short")));need(a.commands.isEmpty());});
 test("missing_completion_is_readonly_then_exact_success",()->{
  var a=new UiAutomation();a.add(new byte[0],"CFIO_MISSING|"+P+"\n");a.add(ascii(N+"\nSUCCESS\n"),ok(P,F));var x=io(a);
  need(x.completion()==null);need(x.completion().equals("SUCCESS"));need(a.commands.get(0).equals(a.commands.get(1)));closed(a);
 });
 test("changed_parent_holds_without_adopting",()->{
  var a=new UiAutomation();a.add(TOKEN,ok(P,F));a.add(new byte[0],"CFIO_MISSING|2000:700:2:directory:1:200\n");var x=io(a);x.readConnector();sanitized(x::completion);closed(a);
 });
 test("partial_payload_exception_sanitized_no_read_replay",()->{
  var a=new UiAutomation();a.failRead(TOKEN,ok(P,F));var x=io(a);sanitized(x::readConnector);reject(x::readConnector);need(a.commands.size()==1);closed(a);
 });
 test("dispatch_unknown_owner_never_replayed",()->{
  var a=new UiAutomation();a.failDispatch();var x=io(a);sanitized(()->x.writeOwner(OWNER));reject(()->x.writeOwner(OWNER));need(a.commands.size()==1);
 });
 test("no_terminal_marker_rejects_payload",()->{var a=new UiAutomation();a.add(TOKEN,"");sanitized(io(a)::readConnector);closed(a);});
 test("multiple_terminal_lines_rejected",()->{var a=new UiAutomation();a.add(TOKEN,ok(P,F)+"EXTRA\n");sanitized(io(a)::readConnector);closed(a);});
 test("foreign_file_mode_rejected",()->{var a=new UiAutomation();a.add(TOKEN,ok(P,F.replace(":600:",":770:")));sanitized(io(a)::readConnector);closed(a);});
 test("missing_with_content_rejected",()->{var a=new UiAutomation();a.add(ascii("x"),"CFIO_MISSING|"+P+"\n");sanitized(io(a)::completion);closed(a);});
 test("input_bound_rejected_no_retry",()->{var a=new UiAutomation();a.add(new byte[8193],ok(P,F));var x=io(a);sanitized(x::readConnector);reject(x::readConnector);closed(a);});
 test("owner_unexpected_stdout_rejected_no_retry",()->{var a=new UiAutomation();a.add(ascii("x"),ok(P,F));var x=io(a);sanitized(()->x.writeOwner(OWNER));reject(()->x.writeOwner(OWNER));closed(a);});
 test("completion_wrong_nonce_rejects",()->{var a=new UiAutomation();a.add(ascii("f".repeat(32)+"\nSUCCESS\n"),ok(P,F));reject(io(a)::completion);closed(a);});
 System.out.println("RESULT cases="+cases+" assertions="+assertions+" failed=0");
 }
}
