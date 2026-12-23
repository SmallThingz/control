package dev.aicore.app.phone

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import dev.aicore.app.phone.mcp.AndroidMcpException
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Real unstable client/asset/file path. The explicit package grant is modeled by the test Context. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class)
class PhoneIntegrationFileTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var source: File
    private lateinit var context: ContextWrapper
    private val producer = "org.example.exporter"
    private val authority = "org.example.reports"
    private val uri = "content://$authority/records%2Fcurrent?q=x%20y"
    private val grant = AtomicBoolean(true)
    private val provider = TestProvider()
    private val admission = PhoneIntegrationFileAdmission({ true }, {}, { it() })
    private val outputRoot get() = File(context.filesDir, "integration-files")

    @Before fun prepare() {
        val application = ApplicationInfo().apply {
            packageName = producer
            uid = Process.myUid() + 1
            flags = ApplicationInfo.FLAG_INSTALLED
        }
        val info = ProviderInfo().apply {
            packageName = producer
            name = TestProvider::class.java.name
            applicationInfo = application
            authority = this@PhoneIntegrationFileTest.authority
            grantUriPermissions = true
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = producer
            applicationInfo = application
            providers = arrayOf(info)
        })
        provider.attachInfo(app, info)
        ShadowContentResolver.registerProviderInternal(authority, provider)
        source = File.createTempFile("producer-", ".bin", app.cacheDir)
        source.writeBytes(byteArrayOf(0, 3, -1, 17))
        provider.open = {
            AssetFileDescriptor(ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY), 0, source.length())
        }
        context = object : ContextWrapper(app) {
            override fun checkUriPermission(target: Uri, pid: Int, uid: Int, flags: Int): Int {
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, flags)
                assertEquals(Process.myPid(), pid)
                assertEquals(Process.myUid(), uid)
                return if (grant.get() && target.toString() == uri) PackageManager.PERMISSION_GRANTED
                    else PackageManager.PERMISSION_DENIED
            }
        }
    }

    private fun save(name: String? = null, access: PhoneIntegrationFileAdmission = admission) =
        savePhoneIntegrationFile(context, producer, uri, name, access)

    private fun error(code: String, act: () -> Unit) =
        assertEquals(code, assertThrows(AndroidMcpException::class.java) { act() }.code)

    private fun noScratch() = assertTrue(context.filesDir.listFiles()!!.none { it.name.startsWith(".integration-incoming-") })
    private fun noOutput() {
        noScratch()
        assertTrue(outputRoot.listFiles().isNullOrEmpty())
    }

    @Test fun binaryDigestUniqueNamesAndExplicitOwnerGrant() {
        val original = ByteArray(320_013) { (it * 39).toByte() }
        source.writeBytes(original)
        val receipt = save()
        val copy = File(receipt.getString("path"))
        assertEquals(outputRoot.canonicalFile, copy.parentFile!!.parentFile)
        assertEquals("file", copy.name)
        assertEquals(copy.parentFile!!.name, java.util.UUID.fromString(copy.parentFile!!.name).toString())
        assertArrayEquals(original, copy.readBytes())
        assertEquals(original.size.toLong(), receipt.getLong("bytes"))
        assertEquals(MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) },
            receipt.getString("sha256"))
        val other = save()
        assertNotEquals(copy.path, other.getString("path"))
        grant.set(false)
        error("provider_denied") { save() }
        grant.set(true)
        error("provider_denied") { savePhoneIntegrationFile(context, "org.other", uri, null, admission) }
        assertEquals(2, provider.opens)
        assertArrayEquals(original, copy.readBytes())
        noScratch()
    }

    @Test fun malformedAuthorityNameAndPathNeverOpen() {
        for (raw in listOf("/data/private", "file:///data/file", "https://$authority/id", "content:$authority",
            "content://10@$authority/a", "content://$authority:42/a", "content://%31$authority/a",
            "content://$authority/one two", "content://$authority/a#b", "content://$authority/%2",
            "content://$authority/a?x=%gg", "content://$authority\\other/x")) {
            error("invalid_request") { savePhoneIntegrationFile(context, producer, raw, "x", admission) }
        }
        for (name in listOf("", ".", "..", "../bad", "/tmp/out", "a\\b", "a\u0000b", "ø".repeat(128))) {
            error("invalid_request") { save(name) }
        }
        error("provider_forbidden") { save(access = PhoneIntegrationFileAdmission({ false }, {}, { it() })) }
        assertEquals(0, provider.opens)
        noOutput()
    }

    @Test fun oversizeAndProviderCloseFailureDiscardStaging() {
        RandomAccessFile(source, "rw").use { it.setLength(100L * 1024 * 1024 + 1) }
        error("provider_result_too_large") { save() }
        noOutput()
        source.writeBytes(byteArrayOf(2))
        provider.open = {
            val descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
            object : AssetFileDescriptor(descriptor, 0, 1) {
                override fun createInputStream(): FileInputStream = object : AutoCloseInputStream(this) {
                    override fun close() {
                        super.close()
                        throw java.io.IOException("test close")
                    }
                }
            }
        }
        error("provider_unavailable") { save() }
        noOutput()
    }

    @Test fun guardedRenameAndPostPublicationGrantLossRetractOnlyOurFile() {
        error("provider_disabled") {
            save(access = PhoneIntegrationFileAdmission({ true }, {}, {
                val staging = context.filesDir.listFiles()!!.single { it.name.startsWith(".integration-incoming-") }
                assertArrayEquals(source.readBytes(), staging.listFiles()!!.single().readBytes())
                assertTrue(outputRoot.listFiles()!!.single().listFiles()!!.isEmpty())
                throw AndroidMcpException("provider_disabled")
            }))
        }
        noOutput()
        error("provider_denied") {
            save(access = PhoneIntegrationFileAdmission({ true }, {}, { commit ->
                commit()
                assertTrue(File(outputRoot.listFiles()!!.single(), "file").isFile)
                grant.set(false)
            }))
        }
        noOutput()
    }

    @Test fun noReplaceCollisionPreservesExistingFile() {
        error("provider_unavailable") {
            save("named.bin", PhoneIntegrationFileAdmission({ true }, {}, { commit ->
                File(outputRoot.listFiles()!!.single(), "named.bin").writeText("existing")
                commit()
            }))
        }
        assertEquals("existing", File(outputRoot.listFiles()!!.single(), "named.bin").readText())
        noScratch()
    }

    @Test fun replacedReservationIsPreservedEvenIfEmpty() {
        val original = File(context.cacheDir, "relocated-reservation")
        error("provider_unavailable") {
            save(access = PhoneIntegrationFileAdmission({ true }, {}, { commit ->
                val slot = outputRoot.listFiles()!!.single()
                Files.move(slot.toPath(), original.toPath())
                Files.createDirectory(slot.toPath())
                commit()
            }))
        }
        assertTrue(outputRoot.listFiles()!!.single().listFiles()!!.isEmpty())
        assertTrue(original.isDirectory)
        noScratch()
    }

    @Test fun stagingSiblingIsNeverPublishedOrRemoved() {
        error("provider_unavailable") {
            save(access = PhoneIntegrationFileAdmission({ true }, {}, { commit ->
                val stage = context.filesDir.listFiles()!!.single { it.name.startsWith(".integration-incoming-") }
                File(stage, "sibling").writeText("independent")
                commit()
            }))
        }
        assertTrue(outputRoot.listFiles().isNullOrEmpty())
        val stage = context.filesDir.listFiles()!!.single { it.name.startsWith(".integration-incoming-") }
        assertEquals("sibling", stage.listFiles()!!.single().name)
        assertEquals("independent", File(stage, "sibling").readText())
    }

    @Test fun postRenameReplacementAndSiblingSurviveRollback() {
        var published = false
        error("provider_disabled") {
            save("named.bin", PhoneIntegrationFileAdmission({ true }, {
                if (published) {
                    val dir = outputRoot.listFiles()!!.single()
                    val destination = File(dir, "named.bin")
                    Files.delete(destination.toPath())
                    destination.writeText("replacement")
                    File(dir, "sibling").writeText("independent")
                    throw AndroidMcpException("provider_disabled")
                }
            }, { commit -> commit(); published = true }))
        }
        val dir = outputRoot.listFiles()!!.single()
        assertEquals("replacement", File(dir, "named.bin").readText())
        assertEquals("independent", File(dir, "sibling").readText())
        noScratch()
    }

    @Test fun revokedMcpGrantRetiresHeldOpenWhileUriGrantRemains() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val remoteGrant = AtomicBoolean(true)
        provider.open = {
            entered.countDown()
            // A provider may ignore cancellation and interruption. Keep it held until the caller returns.
            while (release.count != 0L) {
                try { release.await() } catch (_: InterruptedException) { }
            }
            try {
                AssetFileDescriptor(ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY), 0, source.length())
            } finally { finished.countDown() }
        }
        val caller = Executors.newSingleThreadExecutor()
        try {
            val result = caller.submit<String> {
                try {
                    save(access = PhoneIntegrationFileAdmission({ true },
                        { if (!remoteGrant.get()) throw AndroidMcpException("provider_denied") },
                        { fail("a retired transfer cannot publish") }))
                    "success"
                } catch (failure: AndroidMcpException) { failure.code }
            }
            assertTrue(entered.await(4, TimeUnit.SECONDS))
            remoteGrant.set(false)
            assertEquals("provider_denied", result.get(4, TimeUnit.SECONDS))
            assertTrue(grant.get())
            noOutput()
        } finally {
            release.countDown()
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            caller.shutdownNow()
        }
    }

    private class TestProvider : ContentProvider() {
        lateinit var open: () -> AssetFileDescriptor
        var opens = 0
        override fun onCreate() = true
        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor {
            check(mode == "r")
            opens++
            return open()
        }
        override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun insert(u: Uri, v: ContentValues?): Uri? = null
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
        override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
        override fun getType(u: Uri): String? = null
    }
}
