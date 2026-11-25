package android.os;
import java.io.*;
/** Host-only descriptor double, no Android or shell execution. */
public class ParcelFileDescriptor implements Closeable {
 public InputStream input; public OutputStream output; public boolean closed;
 public ParcelFileDescriptor(InputStream i,OutputStream o){input=i;output=o;}
 public void close() throws IOException {closed=true;}
 public static class AutoCloseInputStream extends FilterInputStream {
  private final ParcelFileDescriptor fd;
  public AutoCloseInputStream(ParcelFileDescriptor fd){super(fd.input);this.fd=fd;}
  public void close() throws IOException {super.close();fd.close();}
 }
 public static class AutoCloseOutputStream extends FilterOutputStream {
  private final ParcelFileDescriptor fd;
  public AutoCloseOutputStream(ParcelFileDescriptor fd){super(fd.output);this.fd=fd;}
  public void close() throws IOException {super.close();fd.close();}
 }
}
