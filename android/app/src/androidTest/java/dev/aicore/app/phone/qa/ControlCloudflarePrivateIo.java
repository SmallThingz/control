package dev.aicore.app.phone.qa;

import android.app.UiAutomation;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Fixed nonce-owned shell file bridge. Payloads never enter argv, instrumentation streams or receipts. */
final class ControlCloudflarePrivateIo {
    private final UiAutomation automation;
    private final String nonce, directory;
    private final ControlCloudflareGuard.Once once;
    private String parent;
    ControlCloudflarePrivateIo(UiAutomation automation,String nonce,ControlCloudflareGuard.Once once) {
        this.automation=automation;this.nonce=nonce;this.directory=ControlCloudflareGuard.directory(nonce);this.once=once;
    }
    private static byte[] limited(InputStream stream,int limit) throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[1024];
        try {for(int n;(n=stream.read(buffer))!=-1;) {ControlCloudflareGuard.need(n>0&&out.size()+n<=limit,"CF_PRIVATE_IO_BOUND");out.write(buffer,0,n);}return out.toByteArray();}
        finally {Arrays.fill(buffer,(byte)0);}
    }
    private String prefix() {
        return "export LC_ALL=C; set -eu; umask 077; shell_pid=$$; d='"+directory+"'; "
            +"[ ! -L /data/local/tmp ] && [ ! -L \"$d\" ] && [ -d \"$d\" ]; "
            +"p=$(stat -c '%u:%a:%h:%F:%d:%i' \"$d\"); case \"$p\" in 2000:700:*:directory:*) ;; *) exit 70;; esac; ";
    }
    private String readCommand(String name,int bound,boolean optional) {
        ControlCloudflareGuard.need(name.equals("connector.token")||name.equals("completion.txt"),"CF_FIXED_INPUT");
        return prefix()+"f=\"$d/"+name+"\"; "
            +(optional?"if [ ! -e \"$f\" ] && [ ! -L \"$f\" ]; then printf 'CFIO_MISSING|%s\\n' \"$p\" >&2; exit 0; fi; ":"")
            +"[ ! -L \"$f\" ] && [ -f \"$f\" ]; s=$(stat -c '%u:%a:%h:%F:%d:%i' \"$f\"); "
            +"case \"$s\" in 2000:600:1:'regular file':*) ;; *) exit 71;; esac; "
            +"exec 3<\"$f\"; [ \"$(stat -L -c '%u:%a:%h:%F:%d:%i' /proc/$shell_pid/fd/3)\" = \"$s\" ]; "
            +"[ \"$(stat -L -c '%s' /proc/$shell_pid/fd/3)\" -le "+bound+" ]; cat <&3; "
            +"[ \"$(stat -c '%u:%a:%h:%F:%d:%i' \"$f\")\" = \"$s\" ]; "
            +"[ \"$(stat -c '%u:%a:%h:%F:%d:%i' \"$d\")\" = \"$p\" ]; printf 'CFIO_OK|%s|%s\\n' \"$p\" \"$s\" >&2";
    }
    private String writeCommand() {
        return prefix()+"f=\"$d/owner.key\"; [ ! -e \"$f\" ] && [ ! -L \"$f\" ]; set -C; "
            +"cat >\"$f\"; [ ! -L \"$f\" ] && [ -f \"$f\" ]; "
            +"s=$(stat -c '%u:%a:%h:%F:%d:%i' \"$f\"); case \"$s\" in 2000:600:1:'regular file':*) ;; *) exit 72;; esac; "
            +"[ \"$(stat -c '%s' \"$f\")\" = 64 ]; sync -f \"$f\"; "
            +"[ \"$(stat -c '%u:%a:%h:%F:%d:%i' \"$d\")\" = \"$p\" ]; printf 'CFIO_OK|%s|%s\\n' \"$p\" \"$s\" >&2";
    }
    private byte[] transfer(String command,byte[] input,int bound,boolean optional) {
        ParcelFileDescriptor[] fd=null;byte[] payload=null;
        try {
            // API exposes private stdout/stdin/stderr descriptors. No adoptShellPermissionIdentity or global input.
            fd=automation.executeShellCommandRwe(command);
            ControlCloudflareGuard.need(fd!=null&&fd.length==3,"CF_DESCRIPTOR_SHAPE");
            try(OutputStream sink=new ParcelFileDescriptor.AutoCloseOutputStream(fd[1])) {if(input!=null){sink.write(input);sink.flush();}}
            byte[] metadata;
            try(InputStream stdout=new ParcelFileDescriptor.AutoCloseInputStream(fd[0]);
                InputStream stderr=new ParcelFileDescriptor.AutoCloseInputStream(fd[2])) {
                payload=limited(stdout,bound);metadata=limited(stderr,1024);
            }
            String receipt=new String(metadata,StandardCharsets.US_ASCII);Arrays.fill(metadata,(byte)0);
            ControlCloudflareGuard.need(receipt.endsWith("\n")&&receipt.indexOf('\n')==receipt.length()-1,"CF_PRIVATE_TERMINAL");
            String[] parts=receipt.substring(0,receipt.length()-1).split("\\|",-1);
            boolean missing=parts.length==2&&parts[0].equals("CFIO_MISSING")&&optional;
            ControlCloudflareGuard.need(missing||(parts.length==3&&parts[0].equals("CFIO_OK")),"CF_PRIVATE_TERMINAL");
            ControlCloudflareGuard.parent(parts[1]);
            if(parent==null)parent=parts[1];else ControlCloudflareGuard.need(parent.equals(parts[1]),"CF_PARENT_CHANGED");
            if(missing){ControlCloudflareGuard.need(payload.length==0,"CF_MISSING_CONTENT");return null;}
            ControlCloudflareGuard.file(parts[2]);return payload;
        } catch(Throwable unknown) {
            if(payload!=null)Arrays.fill(payload,(byte)0);
            // No exception cause/message or command output may reach JUnit/addResults/logcat.
            throw new IllegalStateException("CF_PRIVATE_IO_UNKNOWN_NO_REPLAY");
        } finally {if(fd!=null)for(ParcelFileDescriptor item:fd)if(item!=null)try{item.close();}catch(Exception ignored){}}
    }
    byte[] readConnector() {
        once.issue(ControlCloudflareGuard.Mutation.READ_CONNECTOR);
        byte[] bytes=transfer(readCommand("connector.token",8192,false),null,8192,false);
        if(!ControlCloudflareGuard.connector(bytes)){if(bytes!=null)Arrays.fill(bytes,(byte)0);throw new IllegalStateException("CF_CONNECTOR_FORMAT");}
        return bytes;
    }
    void writeOwner(byte[] bytes) {
        ControlCloudflareGuard.need(bytes!=null&&bytes.length==64&&new String(bytes,StandardCharsets.US_ASCII).matches("[0-9a-f]{64}"),"CF_OWNER_FORMAT");
        once.issue(ControlCloudflareGuard.Mutation.WRITE_OWNER);
        byte[] out=transfer(writeCommand(),bytes,0,false);ControlCloudflareGuard.need(out.length==0,"CF_PRIVATE_OUTPUT");
    }
    String completion() {
        byte[] out=transfer(readCommand("completion.txt",64,true),null,64,true);
        if(out==null)return null;
        try{return ControlCloudflareGuard.completion(out,nonce);}finally{Arrays.fill(out,(byte)0);}
    }
}
