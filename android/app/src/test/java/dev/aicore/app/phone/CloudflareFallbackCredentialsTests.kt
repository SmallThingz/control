package dev.aicore.app.phone

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class CloudflareFallbackCredentialsTest {
    private val origin = "https://managed.example.com"

    private fun prepared() = CloudflarePreparedNamedSetup(
        CloudflareNamedBinding("account", "tunnel", "zone", "dns", origin, "epoch", "fingerprint", emptyList()),
        CloudflareSecret.of("cloudflare-issued-connector"),
    )

    @Test fun rotateAllCreatesTwoIndependent256BitSecretsOnEveryCall() {
        val encodings = mutableSetOf<String>()
        repeat(32) {
            val pair = CloudflareFallbackCredentials.generate()
            val owner = Base64.getUrlDecoder().decode(pair.ownerKey)
            assertEquals(32, owner.size)
            assertNotNull(McpBearer.supplied(pair.clientBearer))
            assertTrue(encodings.add(owner.toHexString()))
            assertTrue(encodings.add(pair.clientBearer))
            assertFalse(pair.toString().contains(pair.ownerKey))
            assertFalse(pair.toString().contains(pair.clientBearer))
        }
    }

    @Test fun newManagedSetupHasACompleteStableDraftAndRetainsCloudflareValues() {
        val setup = prepared()
        val pair = setup.fallbackForDraft(null, null)
        val repeated = setup.fallbackForDraft(null, null)
        assertEquals(pair.ownerKey, repeated.ownerKey)
        assertEquals(pair.clientBearer, repeated.clientBearer)
        val next = prepared().fallbackForDraft(null, null)
        assertNotEquals(pair.ownerKey, next.ownerKey)
        assertNotEquals(pair.clientBearer, next.clientBearer)
        assertEquals("cloudflare-issued-connector", setup.connectorToken.value())
        assertEquals(origin, setup.binding.publicOrigin)
    }

    @Test fun resumeFillsOnlyMissingCredentialsAndKeepsTheSharedClientAcrossOrigins() {
        val setup = prepared()
        val previous = checkNotNull(CloudflareOAuthConfig.fromFields(origin, "o".repeat(40)))
        val bearer = "a".repeat(64)
        assertEquals(previous.ownerKey, setup.fallbackForDraft(previous, null).ownerKey)
        assertEquals(bearer, setup.fallbackForDraft(null, bearer).clientBearer)
        val complete = setup.fallbackForDraft(previous, bearer)
        assertEquals(previous.ownerKey, complete.ownerKey)
        assertEquals(bearer, complete.clientBearer)
        val other = checkNotNull(CloudflareOAuthConfig.fromFields("https://other.example.com", previous.ownerKey))
        val moved = setup.fallbackForDraft(other, bearer)
        assertNotEquals(other.ownerKey, moved.ownerKey)
        assertEquals(bearer, moved.clientBearer)
    }

    @Test fun malformedOrReusedStoredBearerCannotProduceAPartialPair() {
        val setup = prepared()
        val previous = checkNotNull(CloudflareOAuthConfig.fromFields(origin, "a".repeat(64)))
        assertThrows(IllegalArgumentException::class.java) { setup.fallbackForDraft(previous, "") }
        assertThrows(IllegalArgumentException::class.java) { setup.fallbackForDraft(previous, previous.ownerKey) }
    }
}

class CloudflareLoginHomesTest {
    private fun fixture(test: (Path) -> Unit) {
        val app = Files.createTempDirectory("login-homes-test-")
        try {
            test(Files.createDirectory(app.resolve("no_backup")))
        } finally {
            Files.walk(app).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }

    private fun create(root: Path, boot: Int, elapsed: Long) =
        CloudflareLoginHomes.create(root, { boot }, { elapsed })

    private fun certificate(home: Path): Path {
        val config = Files.createDirectory(home.resolve(".cloudflared"))
        return Files.createFile(config.resolve("cert.pem"))
    }

    @Test fun laterLoginRemovesPreviousBootCertificateAndHome() = fixture { root ->
        val abandoned = create(root, 7, 500)
        val cert = certificate(abandoned)
        val legacy = certificate(Files.createDirectory(root.resolve("cloudflare-login-123")))
        val account = certificate(root.parent)

        val fresh = create(root, 8, 10)
        assertTrue(Files.notExists(cert, NOFOLLOW_LINKS))
        assertTrue(Files.notExists(abandoned, NOFOLLOW_LINKS))
        assertTrue(Files.isDirectory(fresh, NOFOLLOW_LINKS))
        assertTrue(Files.isRegularFile(legacy))
        assertTrue(Files.isRegularFile(account))
    }

    @Test fun requiresStrictCountIncreaseAndFreshPerEntryClockRegression() = fixture { root ->
        val cert = certificate(create(root, 7, 500))
        for ((boot, elapsed) in listOf(7 to 5L, 6 to 5L, 8 to 500L, 8 to 501L, -1 to 5L, 8 to -1L)) {
            create(root, boot, elapsed)
            assertTrue(Files.isRegularFile(cert))
        }
        val readings = ArrayDeque(listOf(5L, 501L))
        // Only the creation sample is early. Every candidate in this sweep is observed later.
        CloudflareLoginHomes.create(root, { 8 }, { if (readings.isEmpty()) 501L else readings.removeFirst() })
        assertTrue(readings.isEmpty())
        assertTrue(Files.isRegularFile(cert))
    }

    @Test fun unknownInputsPreserveHomesAndAllowLogin() = fixture { root ->
        val saved = create(root, 7, 500)
        val cert = certificate(saved)
        val denied = CloudflareLoginHomes.create(root, { throw SecurityException() }, { error("unexpected clock read") })
        val deniedCert = certificate(denied)
        val missingCert = certificate(create(root, -1, 500))
        val unknownClockCert = certificate(create(root, 7, -1))
        val malformed = listOf("07-500", "2147483648-500", "7-9223372036854775808", "7--500").map {
            val name = saved.fileName.toString().replace("-7-500-", "-$it-")
            certificate(Files.createDirectory(root.resolve(name)))
        }
        val fresh = CloudflareLoginHomes.create(root, { 8 }, { throw IllegalStateException() })
        assertTrue(Files.isDirectory(fresh))
        assertTrue(Files.isRegularFile(cert))
        create(root, 8, 10)
        assertTrue(Files.notExists(cert, NOFOLLOW_LINKS))
        for (kept in malformed + listOf(deniedCert, missingCert, unknownClockCert)) assertTrue(Files.isRegularFile(kept))
    }

    @Test fun skipsDirectoryLinksAndUnlinksOnlyCertificateLeaf() = fixture { root ->
        val outside = Files.createDirectory(root.parent.resolve("account"))
        val externalCert = certificate(outside)
        val homeLink = create(root, 7, 500)
        Files.delete(homeLink)
        Files.createSymbolicLink(homeLink, outside)
        val configLink = create(root, 7, 500).resolve(".cloudflared")
        Files.createSymbolicLink(configLink, externalCert.parent)
        val leafHome = create(root, 7, 500)
        Files.createSymbolicLink(Files.createDirectory(leafHome.resolve(".cloudflared")).resolve("cert.pem"), externalCert)
        create(root, 8, 10)
        assertTrue(Files.isSymbolicLink(homeLink))
        assertTrue(Files.isSymbolicLink(configLink))
        assertTrue(Files.notExists(leafHome, NOFOLLOW_LINKS))
        assertTrue(Files.isRegularFile(externalCert))
        val rootLink = Files.createSymbolicLink(root.parent.resolve("alias"), root)
        assertThrows(IllegalStateException::class.java) { create(rootLink, 9, 1) }
    }

    @Test fun keepsUnexpectedFilesAndRetriesPartialCleanup() = fixture { root ->
        val saved = create(root, 7, 500)
        val cert = certificate(saved)
        val other = Files.createFile(cert.resolveSibling("config.yml"))
        create(root, 8, 10)
        assertTrue(Files.notExists(cert, NOFOLLOW_LINKS))
        assertTrue(Files.isRegularFile(other))
        Files.delete(other)
        create(root, 8, 11)
        assertTrue(Files.notExists(saved, NOFOLLOW_LINKS))
    }

    @Test fun sweepLimitsTotalEntriesAndRemovalAttempts() = fixture { root ->
        val homes = List(70) { create(root, 7, 500) }
        var clockReads = 0
        CloudflareLoginHomes.create(root, { 8 }, { clockReads++; 500L })
        assertEquals(65, clockReads) // One creation sample plus 64 entries, all from boot 7.
        create(root, 8, 10)
        assertEquals(4, homes.count { Files.notExists(it, NOFOLLOW_LINKS) })
    }

    @Test fun maintenanceFailureAllowsAllocationAndSpawnFailureRemovesMarkedHome() = fixture { root ->
        val cert = certificate(create(root, 7, 500))
        var reads = 0
        val fresh = CloudflareLoginHomes.create(root, { 8 }, {
            if (++reads == 1) 10L else throw IllegalStateException()
        })
        assertTrue(Files.isRegularFile(cert))
        assertThrows(IllegalStateException::class.java) {
            CloudflareLoginProcess.launchOwned(fresh.toFile(), 1, { _, _ -> }, { throw java.io.IOException() })
        }
        assertTrue(Files.notExists(fresh, NOFOLLOW_LINKS))
    }
}
