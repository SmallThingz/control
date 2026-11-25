import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.IOException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONObject
import org.json.JSONArray

// Only Context is doubled. Files, bounded stream reads, rollback monitor and
// extracted branch bodies execute. Gson supplies the host JsonReader API;
// this is not an Android parser/runtime or directory-latency qualification.
class Context(private val root: File, var failDirectory: Boolean = false) {
    var contexts = 0
    var directories = 0
    val applicationContext: Context get() = this
    fun createDeviceProtectedStorageContext(): Context { contexts++; return this }
    val noBackupFilesDir: File get() {
        directories++
        if (failDirectory) throw SecurityException("synthetic unavailable unused directory")
        return root
    }
}

const val maxBrowserExportOrigins = 32
// @@HELPERS@@
// @@VARIANTS@@

fun main(args: Array<String>) {
    val variant = args[0]
    val root = File(args[1]); check(root.mkdirs())
    val call: (Context, File?, () -> String?) -> String? = when(variant) {
        "candidate" -> CandidateProvider::tunnelProviderBeforeSettingsRecovery
        "baseline-work-control" -> BaselineProvider::tunnelProviderBeforeSettingsRecovery
        "skip-locked-marker" -> NoMarkerProvider::tunnelProviderBeforeSettingsRecovery
        "skip-rollback" -> NoRollbackProvider::tunnelProviderBeforeSettingsRecovery
        else -> error("unknown variant")
    }
    var passed=0; var failed=0
    fun test(name: String, block: (File) -> Unit) {
        val dir=File(root,name);check(dir.mkdirs())
        try { block(dir);passed++;println("PASS $name") }
        catch(t: Throwable) { failed++;println("FAIL $name ${t.javaClass.simpleName}: ${t.message}") }
    }
    fun pending(dir: File, rollback: String? = null): File {
        val p=File(dir,"ce");check(p.mkdirs())
        if(rollback!=null) {File(p,"rollback").writeText("1");File(p,"original.json").writeText(rollback)}
        return p
    }
    fun marker(dir: File, value: String): File = File(dir,"control-settings-recovery").also {it.writeText(value)}
    fun equal(expected: Any?, actual: Any?) { check(expected==actual) {"expected=$expected actual=$actual"} }

    test("unlocked-current-no-unused-context") { d ->
        val context=Context(d);val p=pending(d);var reads=0
        repeat(100) { equal("CHATGPT",call(context,p) {reads++;"CHATGPT"}) }
        equal(100,reads);equal(0,context.contexts);equal(0,context.directories)
    }
    test("unlocked-rollback-authoritative") { d ->
        val context=Context(d);val p=pending(d,"{\"tunnelProvider\":\"CHATGPT\"}")
        marker(d,"CLOUDFLARE")
        equal("CHATGPT",call(context,p) {error("partial live preferences must not win")})
        equal(0,context.directories)
    }
    test("unlocked-does-not-touch-inaccessible-unused-dp") { d ->
        val context=Context(d,true)
        equal("CLOUDFLARE",call(context,pending(d)) {"CLOUDFLARE"})
        equal(0,context.contexts);equal(0,context.directories)
    }
    test("unlocked-missing-original-fails-closed") { d ->
        val p=pending(d);File(p,"rollback").writeText("1")
        equal(null,call(Context(d),p) {error("must not read partial prefs")})
    }
    test("unlocked-oversized-original-fails-closed") { d ->
        val p=pending(d," ".repeat(65537))
        equal(null,call(Context(d),p) {error("must not read partial prefs")})
    }
    test("unlocked-missing-key-remains-null") { d ->
        equal(null,call(Context(d),pending(d,"{}")) {error("must not fall back")})
    }
    test("unlocked-null-current-remains-null") { d ->
        equal(null,call(Context(d),pending(d)) {null})
    }
    test("fresh-current-no-cross-call-cache") { d ->
        val c=Context(d);val p=pending(d)
        equal("CHATGPT",call(c,p) {"CHATGPT"});equal("CLOUDFLARE",call(c,p) {"CLOUDFLARE"})
    }
    test("fresh-rollback-no-cross-call-cache") { d ->
        val c=Context(d);val p=pending(d,"{\"tunnelProvider\":\"CHATGPT\"}")
        equal("CHATGPT",call(c,p) {error("partial prefs")})
        File(p,"original.json").writeText("{\"tunnelProvider\":\"CLOUDFLARE\"}")
        equal("CLOUDFLARE",call(c,p) {error("partial prefs")})
    }
    test("locked-absent-marker-reads-current-once") { d ->
        val c=Context(d);var reads=0
        equal("CHATGPT",call(c,null) {reads++;"CHATGPT"});equal(1,reads)
        equal(1,c.contexts);equal(1,c.directories)
    }
    test("locked-marker-wins-over-current") { d ->
        val c=Context(d);marker(d,"CHATGPT")
        equal("CHATGPT",call(c,null) {error("marker must win")});equal(1,c.directories)
    }
    test("locked-empty-marker-preserved") { d ->
        marker(d,"");equal("",call(Context(d),null) {error("must not fall back")})
    }
    test("locked-sixteen-byte-boundary") { d ->
        marker(d,"x".repeat(16));equal("x".repeat(16),call(Context(d),null) {error("must not fall back")})
    }
    test("locked-seventeen-byte-marker-fails-closed") { d ->
        marker(d,"x".repeat(17));equal(null,call(Context(d),null) {error("must not fall back")})
    }
    test("locked-directory-marker-fails-closed") { d ->
        check(File(d,"control-settings-recovery").mkdir());equal(null,call(Context(d),null) {error("must not fall back")})
    }
    test("locked-inaccessible-directory-error-preserved") { d ->
        val c=Context(d,true);var reads=0
        val error=runCatching {call(c,null) {reads++;"CHATGPT"}}.exceptionOrNull()
        check(error is SecurityException);equal(0,reads);equal(1,c.directories)
    }
    test("locked-marker-fresh-on-every-call") { d ->
        val c=Context(d);val file=marker(d,"CHATGPT")
        equal("CHATGPT",call(c,null) {error("marker must win")});file.writeText("CLOUDFLARE")
        equal("CLOUDFLARE",call(c,null) {error("marker must win")});equal(2,c.directories)
    }
    test("current-read-exception-still-propagates") { d ->
        val expected=IllegalStateException("synthetic current failure")
        val actual=runCatching {call(Context(d),pending(d)) {throw expected}}.exceptionOrNull()
        check(actual===expected)
    }
    test("transaction-monitor-still-guards-read") { d ->
        val pool=Executors.newSingleThreadExecutor();val started=CountDownLatch(1);val c=Context(d);val p=pending(d)
        try {
            lateinit var future: java.util.concurrent.Future<String?>
            CommittedPhoneSettings.access {
                future=pool.submit<String?> {started.countDown();call(c,p) {"CHATGPT"}}
                check(started.await(5,TimeUnit.SECONDS))
                try {future.get(100,TimeUnit.MILLISECONDS);error("read escaped transaction monitor")}
                catch(expected:TimeoutException) {equal(0,c.contexts)}
            }
            equal("CHATGPT",future.get(5,TimeUnit.SECONDS))
        } finally {pool.shutdown()}
    }
    println("RESULT passed=$passed failed=$failed")
    if(failed!=0) throw AssertionError("$failed controls failed")
}
