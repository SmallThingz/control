import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static smallthingz.ui.components.NativeOutlineFloatingContract.*;

/** Host extraction scaffold: real Java files/locks, synthetic Android stat/open/fsync. */
class AdmissionControl {
    // Deliberate sole path substitution: shadows the contract's /data constant.
    private static String DATA;
    private static Path owned;
    private static State state;
    private static int tests, passed;
    private static final int UID = 10743;
    private static final long PDEV = 11, PINO = 12, FDEV = 21, FINO = 22;
    private static final String NONCE = "1".repeat(32), FIXTURE = "2".repeat(64);
    private static final String REFERENCE = "3".repeat(64), EVIDENCE = "4".repeat(64);
    private interface Check { void run() throws Exception; }
    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    private static void test(String name, Check body) {
        tests++;
        try { body.run(); passed++; System.out.println("{\"name\":\"" + name + "\",\"passed\":true}"); }
        catch (Throwable error) {
            System.out.println("{\"name\":\"" + name + "\",\"passed\":false}");
            System.err.println(name); error.printStackTrace(System.err);
        }
    }
    private static void rejected(Check body) throws Exception {
        try { body.run(); } catch (IllegalStateException | NumberFormatException expected) { return; }
        throw new AssertionError("Invalid input accepted");
    }

    // Only these tiny stand-ins satisfy the selected Android stat references. No Android classes load.
    private static final class StructStat {
        int st_mode, st_uid;
        long st_nlink, st_dev, st_ino, st_size;
        StructStat(int mode, int uid, long links, long dev, long ino, long size) {
            st_mode=mode; st_uid=uid; st_nlink=links; st_dev=dev; st_ino=ino; st_size=size;
        }
    }
    private static final class OsConstants {
        static final int O_WRONLY=1, O_NOFOLLOW=2, O_APPEND=4; // Fake bit tokens, not a native open.
        static boolean S_ISDIR(int mode) { return (mode & 0170000) == 0040000; }
        static boolean S_ISREG(int mode) { return (mode & 0170000) == 0100000; }
    }
    private static StructStat parentStat() { return new StructStat(0040700, UID, 2, PDEV, PINO, 0); }
    private static StructStat fileStat(long size) { return new StructStat(0100600, UID, 1, FDEV, FINO, size); }
    private static final class State {
        Path parent, file;
        String fault;
        StructStat parentOverride;
        int opens, parentStats, fileStats, descriptorStats, syncs, receipts;
        final List<String> events = new ArrayList<>();
        final Map<FileDescriptor, FileOutputStream> handles = new HashMap<>();
        final Map<String,Object> receipt = new LinkedHashMap<>();
        byte[] printed = new byte[0];
    }
    private static final class Os {
        static StructStat lstat(String path) throws Exception {
            Path p = Path.of(path).toAbsolutePath().normalize();
            check(p.startsWith(owned), "Fake Os escaped owned RAM");
            if (p.equals(state.parent)) {
                state.parentStats++; state.events.add("parent" + state.parentStats);
                if (state.parentOverride != null) return state.parentOverride;
                StructStat stat = parentStat();
                if ("parent_initial".equals(state.fault) && state.parentStats == 1) stat.st_uid++;
                if ("parent_late".equals(state.fault) && state.parentStats == 2) stat.st_ino++;
                if ("parent_final".equals(state.fault) && state.parentStats == 3) stat.st_dev++;
                return stat;
            }
            check(p.equals(state.file), "Unexpected fake lstat path");
            state.fileStats++; state.events.add("file" + state.fileStats);
            StructStat stat = fileStat(Files.size(p));
            if ("file_initial".equals(state.fault) && state.fileStats == 1) stat.st_ino++;
            if ("file_final".equals(state.fault) && state.fileStats == 2) stat.st_ino++;
            return stat;
        }
        static FileDescriptor open(String path, int flags, int mode) throws Exception {
            check(Path.of(path).equals(state.file) && state.file.startsWith(owned), "Open escaped owned RAM");
            check(flags == (OsConstants.O_WRONLY | OsConstants.O_NOFOLLOW | OsConstants.O_APPEND) && mode == 0,
                    "Exact no-create append/nofollow tokens required");
            state.opens++; state.events.add("open");
            check(Files.isRegularFile(state.file), "Only an existing owned regular file may be opened");
            FileOutputStream handle = new FileOutputStream(state.file.toFile(), true);
            FileDescriptor descriptor = handle.getFD();
            state.handles.put(descriptor, handle);
            return descriptor;
        }
        static StructStat fstat(FileDescriptor descriptor) throws Exception {
            check(state.handles.containsKey(descriptor), "Unknown synthetic descriptor");
            state.descriptorStats++; state.events.add("fstat" + state.descriptorStats);
            StructStat stat = fileStat(Files.size(state.file));
            if ("descriptor_late".equals(state.fault) && state.descriptorStats == 1) stat.st_dev++;
            if ("descriptor_post".equals(state.fault) && state.descriptorStats == 2) stat.st_nlink++;
            return stat;
        }
        static void fsync(FileDescriptor descriptor) throws Exception {
            check(state.handles.containsKey(descriptor), "Unknown synthetic descriptor");
            state.syncs++; state.events.add("fsync");
            // Inject faults after the real full Java write; this does NOT simulate native short write semantics.
            if ("unknown_after_write".equals(state.fault)) throw new java.io.IOException("synthetic fsync outcome unknown");
            if ("partial_after_write".equals(state.fault)) Files.write(state.file, new byte[]{'p','a','r','t'});
            if ("trailing_after_write".equals(state.fault)) Files.writeString(state.file, "trailing", java.nio.file.StandardOpenOption.APPEND);
        }
    }
    private static final class Receipt {
        Receipt put(String key, Object value) { state.receipt.put(key,value); return this; }
        public String toString() { return "SYNTHETIC_REPORT_ONLY"; }
    }
    private static Receipt common(String mode, String nonce) {
        state.receipts++; state.events.add("receipt");
        check("admit".equals(mode) && NONCE.equals(nonce), "Unexpected report");
        return new Receipt();
    }

    // The host script inserts these exact method source spans, without body edits:
    // admit, integer, validateParent, validateFile, digest.
    /*__EXACT_HELPER_METHODS__*/

    private static void setup(String name, byte[] initial) throws Exception {
        state = new State();
        Path caseRoot = owned.resolve(name); Files.createDirectory(caseRoot);
        DATA = caseRoot.toString() + "/";
        state.parent = caseRoot.resolve("outline-floating-" + NONCE); Files.createDirectory(state.parent);
        state.file = state.parent.resolve("admission.txt"); Files.write(state.file, initial);
    }
    private static String[] args() {
        return new String[]{"admit", NONCE, FIXTURE, REFERENCE, "42", EVIDENCE, "proceed",
                "10743", "11", "12", "21", "22"};
    }
    private static Throwable invoke(String[] arguments) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Throwable failure = null;
        try (PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            try { admit(arguments); } catch (Throwable error) { failure = error; }
            finally { System.setOut(original); }
        }
        state.printed = output.toByteArray();
        // The selected writer closes its FileOutputStream(fd). Closing the fake open owner's
        // alias is cleanup only; no deletion/truncation or writer retry occurs here.
        for (FileOutputStream handle : state.handles.values()) handle.close();
        state.handles.clear();
        return failure;
    }
    private static void held(Throwable error) {
        check(error != null && state.receipts == 0 && state.printed.length == 0, "Failure reported success");
        check(state.opens <= 1, "Open replayed");
    }
    private static void predicates() {
        test("real_file_predicate_empty_and_postwrite_acceptance", () -> {
            validateFile(fileStat(0), UID,FDEV,FINO,true);
            validateFile(fileStat(312), UID,FDEV,FINO,false);
            rejected(() -> validateFile(fileStat(1), UID,FDEV,FINO,true));
        });
        Map<String,java.util.function.Consumer<StructStat>> bad = new LinkedHashMap<>();
        bad.put("directory", s -> s.st_mode=0040600); bad.put("symlink", s -> s.st_mode=0120600);
        bad.put("group_read", s -> s.st_mode=0100640); bad.put("special_mode", s -> s.st_mode=0104600);
        bad.put("uid", s -> s.st_uid++); bad.put("nlink_zero", s -> s.st_nlink=0); bad.put("nlink_two", s -> s.st_nlink=2);
        bad.put("device", s -> s.st_dev++); bad.put("inode", s -> s.st_ino++);
        for (Map.Entry<String,java.util.function.Consumer<StructStat>> e : bad.entrySet())
            test("real_file_predicate_rejects_" + e.getKey(), () -> {
                StructStat stat=fileStat(0); e.getValue().accept(stat);
                rejected(() -> validateFile(stat,UID,FDEV,FINO,true));
                rejected(() -> validateFile(stat,UID,FDEV,FINO,false));
            });
        test("exact_inode_integer_boundaries_and_invalid_forms", () -> {
            check(integer("0")==0 && integer("9223372036854775807")==Long.MAX_VALUE, "Long boundaries");
            for(String value : List.of("-1","01","+1"," 1","1 ","1.0","9223372036854775808","10000000000000000000"))
                rejected(() -> integer(value));
        });
        test("real_parent_predicate_accepts_exact_0700_identity", () -> {
            setup("parent-predicate-good",new byte[0]);
            validateParent(state.parent.toFile(),UID,PDEV,PINO);
            check(state.opens==0,"Parent predicate opened a file");
        });
        Map<String,java.util.function.Consumer<StructStat>> badParent=new LinkedHashMap<>();
        badParent.put("regular_file",s->s.st_mode=0100700); badParent.put("symlink",s->s.st_mode=0120700);
        badParent.put("group_search",s->s.st_mode=0040710); badParent.put("special_mode",s->s.st_mode=0042700);
        badParent.put("uid",s->s.st_uid++); badParent.put("device",s->s.st_dev++); badParent.put("inode",s->s.st_ino++);
        for(Map.Entry<String,java.util.function.Consumer<StructStat>> e:badParent.entrySet())
            test("real_parent_predicate_rejects_"+e.getKey(),()->{
                setup("parent-predicate-"+e.getKey(),new byte[0]);
                state.parentOverride=parentStat();e.getValue().accept(state.parentOverride);
                rejected(()->validateParent(state.parent.toFile(),UID,PDEV,PINO));
                check(state.opens==0,"Bad parent reached open");
            });
    }
    private static void flow() {
        test("exact_real_append_flow_and_canonical_report_fields", () -> {
            setup("success",new byte[0]); Throwable failure=invoke(args()); check(failure==null,"Valid append failed: "+failure);
            byte[] expected=admission("proceed",NONCE,FIXTURE,REFERENCE,42,EVIDENCE).getBytes(StandardCharsets.US_ASCII);
            check(Arrays.equals(expected,Files.readAllBytes(state.file)),"Canonical file contents");
            check(state.receipts==1 && state.opens==1 && state.syncs==1,"One-use success counters");
            check(state.events.equals(List.of("parent1","file1","open","parent2","fstat1","fsync","fstat2","fstat3","parent3","file2","receipt")),"Exact writer event order: "+state.events);
            check(state.receipt.get("admission_sha256").equals(digest(expected)),"Reported content digest");
            check(state.receipt.get("bytes").equals(expected.length) && state.receipt.get("fixture_uid").equals(UID),"Reported size/UID");
            check(state.receipt.get("file_ino").equals(FINO) && state.receipt.get("parent_ino").equals(PINO),"Reported inode binding");
            check(state.receipt.get("fixture_sha256").equals(FIXTURE) && state.receipt.get("reference_sha256").equals(REFERENCE)
                    && state.receipt.get("evidence_sha256").equals(EVIDENCE),"Reported hashes");
        });
        test("second_admission_refused_and_original_preserved", () -> {
            setup("reuse",new byte[0]); check(invoke(args())==null,"First write failed");
            byte[] original=Files.readAllBytes(state.file); state.opens=0; state.receipts=0; state.fault=null;
            Throwable error=invoke(args()); held(error); check(state.opens==0,"Reused inode opened");
            check(Arrays.equals(original,Files.readAllBytes(state.file)),"Original receipt changed");
        });
        for (String kind : List.of("partial","trailing"))
            test("existing_"+kind+"_receipt_refused_without_open", () -> {
                byte[] initial=(kind.equals("partial") ? "nativeui-outline" : admission("proceed",NONCE,FIXTURE,REFERENCE,42,EVIDENCE)+"trailing").getBytes(StandardCharsets.US_ASCII);
                setup("existing-"+kind,initial); held(invoke(args())); check(state.opens==0,"Nonempty inode opened");
                check(Arrays.equals(initial,Files.readAllBytes(state.file)),"Existing bytes overwritten");
            });
        for (String fault : List.of("parent_initial","file_initial","parent_late","descriptor_late","descriptor_post","parent_final","file_final"))
            test("writer_rejects_"+fault+"_identity_drift", () -> {
                setup(fault,new byte[0]); state.fault=fault; held(invoke(args()));
                boolean post=fault.equals("descriptor_post")||fault.equals("parent_final")||fault.equals("file_final");
                check(Files.size(state.file)==(post ? admission("proceed",NONCE,FIXTURE,REFERENCE,42,EVIDENCE).length() : 0),"Unexpected write phase");
            });
        for (String fault : List.of("partial_after_write","trailing_after_write","unknown_after_write"))
            test("injected_"+fault+"_holds_without_report_or_replay", () -> {
                setup(fault,new byte[0]); state.fault=fault; Throwable error=invoke(args()); held(error);
                if (fault.equals("unknown_after_write")) check(error instanceof java.io.IOException,"Unknown fsync error lost");
                else check(error instanceof IllegalStateException,"Length mismatch not rejected");
                byte[] original=Files.readAllBytes(state.file); check(original.length>0,"Unknown bytes discarded");
                state.fault=null; state.opens=0; held(invoke(args())); check(state.opens==0,"Unknown outcome replayed");
                check(Arrays.equals(original,Files.readAllBytes(state.file)),"Unknown bytes overwritten");
            });
        test("real_same_jvm_overlapping_lock_refuses_before_write", () -> {
            setup("lock",new byte[0]);
            try(FileOutputStream holder=new FileOutputStream(state.file.toFile(),true); FileLock lock=holder.getChannel().lock()) {
                Throwable error=invoke(args()); held(error);
                check(error instanceof OverlappingFileLockException,"Expected real overlapping lock refusal: "+error);
                check(Files.size(state.file)==0 && state.descriptorStats==0,"Write/validation after lock refusal");
            }
        });
        test("real_canonical_path_refuses_owned_ram_symlink", () -> {
            setup("alias",new byte[0]); Path target=state.parent.resolve("target.txt");
            Files.move(state.file,target); Files.createSymbolicLink(state.file,target);
            held(invoke(args())); check(state.opens==0 && state.parentStats==0,"Alias reached metadata/open");
            check(Files.size(target)==0,"Alias target changed");
        });
        test("invalid_argument_count_uid_task_hash_or_inode_stops_before_metadata", () -> {
            setup("arguments",new byte[0]); List<String[]> variants=new ArrayList<>();
            variants.add(Arrays.copyOf(args(),11));
            for(String uid:List.of("9999","100000","010743","+10743")) {String[] a=args();a[7]=uid;variants.add(a);}
            for(int index:new int[]{1,2,3,5}) {String[] a=args();a[index]="BAD";variants.add(a);}
            for(String task:List.of("042","+42","2147483648")) {String[] a=args();a[4]=task;variants.add(a);}
            for(int index:new int[]{8,9,10,11}) {String[] a=args();a[index]="01";variants.add(a);}
            for(String[] a:variants) {held(invoke(a));check(state.events.isEmpty(),"Invalid argument reached metadata");}
        });
    }
    public static void main(String[] args) throws Exception {
        owned=Path.of(args[0]).toRealPath();
        check(owned.toString().equals("/dev/shm/codex-outline-floating-20261125/admission-host-01/cases"),"Wrong owned output");
        predicates(); flow();
        System.out.println("{\"summary\":true,\"tests\":"+tests+",\"passed\":"+passed+"}");
        if(tests!=passed) System.exit(1);
    }
}
