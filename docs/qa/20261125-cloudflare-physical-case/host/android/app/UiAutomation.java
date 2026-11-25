package android.app;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
/** Host-only scripted streams; never executes shell commands. */
public class UiAutomation {
 public final List<String> commands=new ArrayList<>();
 public final List<ByteArrayOutputStream> writes=new ArrayList<>();
 public final List<ParcelFileDescriptor[]> descriptors=new ArrayList<>();
 public final Deque<Reply> replies=new ArrayDeque<>();
 public static class Reply {
  byte[] out,err; boolean failRead,failDispatch;
  Reply(byte[] o,String e){out=o;err=e.getBytes(StandardCharsets.US_ASCII);}
 }
 public void add(byte[] out,String err){replies.add(new Reply(out,err));}
 public void failRead(byte[] out,String err){Reply r=new Reply(out,err);r.failRead=true;replies.add(r);}
 public void failDispatch(){Reply r=new Reply(new byte[0],"");r.failDispatch=true;replies.add(r);}
 public ParcelFileDescriptor[] executeShellCommandRwe(String command) {
  commands.add(command); Reply r=replies.remove();
  if(r.failDispatch)throw new IllegalStateException("SYNTHETIC_PRIVATE_SENTINEL");
  ByteArrayOutputStream stdin=new ByteArrayOutputStream();writes.add(stdin);
  InputStream stdout=r.failRead?new InputStream(){int count;
   public int read()throws IOException {if(count++<r.out.length)return r.out[count-1]&255;throw new IOException("SYNTHETIC_PRIVATE_SENTINEL");}
  }:new ByteArrayInputStream(r.out);
  ParcelFileDescriptor[] f={new ParcelFileDescriptor(stdout,null),new ParcelFileDescriptor(null,stdin),
   new ParcelFileDescriptor(new ByteArrayInputStream(r.err),null)};
  descriptors.add(f);return f;
 }
}
