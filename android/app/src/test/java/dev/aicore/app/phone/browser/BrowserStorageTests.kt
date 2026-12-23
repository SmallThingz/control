package dev.aicore.app.phone.browser

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BrowserAppStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val directory get() = File(temporary.root, "sites")
    private fun store() = BrowserAppStore(directory)

    @Test fun drawingFolderIsListedAndRevisionsFollowItsNativeEntry() {
        val folder = File(directory, "form").apply { mkdirs() }
        val entry = File(folder, "drawing.ui")
        entry.writeText("""{"inputs":[],"submit":"Run"}""")
        assertEquals(listOf("form"), store().list().map { it.id })
        val first = requireNotNull(store().read("form"))
        assertEquals(entry.readText(), first.drawing)
        assertEquals("", first.html)
        entry.writeText("""{"inputs":[],"submit":"Preview"}""")
        val changed = requireNotNull(store().read("form"))
        assertEquals(first.originId, changed.originId)
        assertNotEquals(BrowserAppSnapshot(first).revision, BrowserAppSnapshot(changed).revision)
        File(folder, "index.html").writeText("<p>Web entry wins explicitly</p>")
        val web = requireNotNull(store().read("form"))
        assertNull(web.drawing)
        assertEquals("<p>Web entry wins explicitly</p>", web.html)
        assertNotEquals(BrowserAppSnapshot(changed).revision, BrowserAppSnapshot(web).revision)
        entry.writeBytes(byteArrayOf(0xff.toByte()))
        assertEquals(web.html, requireNotNull(store().read("form")).html)
        entry.writeText("x".repeat(DrawingAppSpec.MAX_BYTES + 1))
        assertEquals(web.html, requireNotNull(store().read("form")).html)
        File(folder, "index.html").writeText("")
        assertEquals(listOf("form"), store().list().map { it.id })
        assertEquals("", requireNotNull(store().read("form")).html)
    }

    @Test fun absentEmptyAndOversizedDrawingEntriesAreNotOpened() {
        val folder = File(directory, "form").apply { mkdirs() }
        assertNull(store().read("form"))
        val entry = File(folder, "drawing.ui")
        entry.writeText("")
        assertNull(store().read("form"))
        assertTrue(store().list().isEmpty())
        entry.writeText("x".repeat(DrawingAppSpec.MAX_BYTES + 1))
        assertNull(store().read("form"))
        assertTrue(store().list().isEmpty())
    }

    @Test fun folderBootRequestRequiresABackendAndChangesTheApprovalSnapshot() {
        val folder = File(directory, "notes").apply { mkdirs() }
        File(folder, "index.html").writeText("<p>Notes</p>")
        val request = File(folder, "autostart")
        request.writeText("boot\n")
        assertNull(store().read("notes"))

        val script = File(folder, "start.sh")
        script.writeText("printf ready")
        val boot = BrowserAppSnapshot(requireNotNull(store().read("notes")))
        assertTrue(boot.app.bootAutostart)
        val approval = requireNotNull(LocalAppBootApproval.from(boot.app))
        assertEquals(backendApproval("printf ready", null), approval.digest)

        request.writeText("always")
        assertNull(store().read("notes"))
        assertTrue(request.delete())
        val manual = BrowserAppSnapshot(requireNotNull(store().read("notes")))
        assertFalse(manual.app.bootAutostart)
        assertNull(LocalAppBootApproval.from(manual.app))
        assertNotEquals(boot.revision, manual.revision)
    }

    @Test fun independentInstancesSeeCommittedTitleAndExactMarkup() {
        val writer = store()
        val viewer = store()
        val html = "<style>p{color:blue}</style>\n<p>🍊</p><script>document.title='柑橘'</script>"
        assertTrue(viewer.list().isEmpty())
        assertNull(viewer.read("notes"))
        assertFalse(writer.remove("notes"))
        val summary = writer.put("notes", "私の notes", html)
        assertEquals(BrowserAppSummary("notes", "私の notes", requireNotNull(viewer.read("notes")).originId), summary)
        writer.put("a-2", "A", "<p>A</p>")
        assertEquals(listOf("a-2", "notes"), viewer.list().map { it.id })
        val origin = requireNotNull(viewer.read("notes")).originId
        assertEquals(BrowserApp("notes", "私の notes", html, origin), viewer.read("notes"))
        writer.put("notes", "Next", "<p>new</p>")
        assertEquals(BrowserApp("notes", "Next", "<p>new</p>", origin), viewer.read("notes"))
        assertTrue(viewer.remove("notes"))
        assertNull(writer.read("notes"))
    }

    @Test fun originSurvivesCrossStoreOverwriteAndRotatesOnRecreation() {
        val first = store()
        val second = store()
        first.put("notes", "Title", "HTML")
        val original = requireNotNull(second.read("notes")).originId
        assertTrue(original.matches(Regex("[0-9a-f]{32}")))
        second.put("notes", "New title", "New HTML")
        assertEquals(original, requireNotNull(first.read("notes")).originId)
        assertTrue(first.remove("notes"))
        second.put("notes", "Title", "HTML")
        val recreated = requireNotNull(first.read("notes")).originId
        assertNotEquals(original, recreated)
        assertEquals(recreated, requireNotNull(store().read("notes")).originId)
    }

    @Test fun changeNotificationSeesCommittedRowsAndDetectsSameSlugReplacement() {
        val viewer = store()
        val snapshots = mutableListOf<List<BrowserAppSummary>>()
        val writer = BrowserAppStore(directory) { snapshots.add(viewer.list()) }
        val first = writer.put("notes", "Notes", "one")
        assertEquals(first, writer.put("notes", "Notes", "two"))
        assertFalse(writer.remove("missing"))
        assertThrows(IllegalArgumentException::class.java) { writer.put("notes", "", "bad") }
        assertTrue(writer.remove("notes"))
        val replacement = writer.put("notes", "Notes", "two")
        assertEquals(listOf(listOf(first), listOf(first), emptyList(), listOf(replacement)), snapshots)
        assertNotEquals(first.originId, replacement.originId)
        assertEquals(replacement.originId, requireNotNull(viewer.read("notes")).originId)
    }

    @Test fun legacyRecordAcquiresOneDurableOriginOnRead() {
        assertTrue(directory.mkdirs())
        java.io.DataOutputStream(File(directory, "notes.site").outputStream()).use { out ->
            out.writeInt(1)
            for (value in listOf("Old title", "Old HTML")) {
                val bytes = value.toByteArray()
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
        val listed = store().list().single()
        val original = requireNotNull(store().read("notes"))
        assertEquals(original.originId, listed.originId)
        assertEquals("Old HTML", original.html)
        assertEquals(original, store().read("notes"))
        store().put("notes", "Updated", "New HTML")
        assertEquals(original.originId, requireNotNull(store().read("notes")).originId)
    }

    @Test fun rejectsPathsMalformedSlugsAndInvalidTextBeforeChangingExistingRecord() {
        val store = store()
        for (id in listOf("", "../x", "a/b", "/x", "%2e", "A", "-a", "a-", "a--b", "a_b", "a".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { store.put(id, "A", "B") }
            assertThrows(IllegalArgumentException::class.java) { store.read(id) }
            assertThrows(IllegalArgumentException::class.java) { store.remove(id) }
        }
        val id = "a".repeat(BrowserAppStore.MAX_ID_LENGTH)
        val title = "é".repeat(BrowserAppStore.MAX_TITLE_BYTES / 2)
        val html = "😀".repeat(BrowserAppStore.MAX_HTML_BYTES / 4)
        store.put(id, title, html)
        val original = requireNotNull(store.read(id))
        for (bad in listOf("", "  ", "a\nb", title + "x", "\uD800")) {
            assertThrows(IllegalArgumentException::class.java) { store.put(id, bad, "x") }
        }
        for (bad in listOf("", html + "x", "\uDC00")) {
            assertThrows(IllegalArgumentException::class.java) { store.put(id, "changed", bad) }
        }
        assertEquals(original, store.read(id))
    }

    @Test fun fullStoreCanReplaceAndRemoveAndIgnoresAbandonedWrite() {
        val store = store()
        repeat(BrowserAppStore.MAX_APPS) { store.put("site-$it", "Title", "HTML") }
        File(directory, ".pending").writeText("partial")
        assertEquals(BrowserAppStore.MAX_APPS, store.list().size)
        assertThrows(IllegalArgumentException::class.java) { store.put("extra", "Title", "HTML") }
        store.put("site-0", "Updated", "Next")
        assertTrue(store.remove("site-1"))
        store.put("extra", "Extra", "Extra")
        assertEquals(BrowserAppStore.MAX_APPS, store.list().size)
    }

    @Test fun simultaneousCallersSeeWholeVersions() {
        val store = store()
        store.put("shared", "seed", "seed")
        val workers = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..4).map { index -> Callable {
                val client = store()
                repeat(12) { revision ->
                    val tag = "writer-$index-$revision"
                    client.put("shared", tag, tag)
                    val seen = requireNotNull(client.read("shared"))
                    assertEquals(seen.title, seen.html)
                }
            } }
            workers.invokeAll(tasks).forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun folderCapturesLocalFilesAndRotatesIdentityOnReplacement() {
        val folder = File(directory, "notes").apply { mkdirs() }
        folder.resolve("index.html").writeText("hello")
        folder.resolve("start.sh").writeText("echo hello")
        folder.resolve("backend.port").writeText("8080\n")
        val css = folder.resolve("ui").apply { mkdir() }.resolve("theme.css")
        css.writeText("p{}")
        folder.resolve("ui/data.json").writeText("""{"count":2}""")
        folder.resolve("ui/reader.woff2").writeBytes(byteArrayOf(0x77, 0x4f, 0x46, 0x32))
        val original = requireNotNull(store().read("notes"))
        assertEquals("notes", original.title)
        assertEquals("echo hello", original.startScript)
        assertEquals(8080, original.backendPort)
        assertEquals(setOf("ui/theme.css", "ui/data.json", "ui/reader.woff2"), original.assets.keys)
        val origin = BrowserAppOrigin(original.originId)
        val data = original.assets.getValue(requireNotNull(origin.assetPath(java.net.URI(origin.entry + "ui/data.json"))))
        assertEquals("application/json", data.mime)
        assertEquals("""{"count":2}""", data.open().bufferedReader().use { it.readText() })
        assertEquals("font/woff2", original.assets.getValue("ui/reader.woff2").mime)
        val snapshot = BrowserAppSnapshot(original)
        css.writeText("body{}")
        val changed = requireNotNull(store().read("notes"))
        assertEquals(original.originId, changed.originId)
        assertEquals("p{}", original.assets.getValue("ui/theme.css").open().reader().readText())
        assertNotEquals(snapshot.revision, BrowserAppSnapshot(changed).revision)
        folder.resolve("backend.port").writeText("8081")
        assertNotEquals(BrowserAppSnapshot(changed).revision, BrowserAppSnapshot(requireNotNull(store().read("notes"))).revision)
        folder.deleteRecursively()
        folder.mkdir()
        folder.resolve("index.html").writeText("new")
        assertNotEquals(original.originId, store().list().single().originId)
    }

    @Test fun incompleteFolderShadowsLegacyAndInvalidNeighborsAreIsolated() {
        store().put("old", "Legacy", "Keep")
        val folder = File(directory, "old").apply { mkdir() }
        val good = File(directory, "good").apply { mkdir() }
        good.resolve("index.html").writeText("good")
        assertEquals(listOf("good"), store().list().map { it.id })
        assertNull(store().read("old"))
        folder.resolve("index.html").writeText("new")
        folder.resolve("backend.port").writeText("9000")
        assertNull(store().read("old"))
        val script = folder.resolve("start.sh")
        script.writeText("run")
        for (value in listOf("80", "65536", "9000\n9001", " 9000")) {
            folder.resolve("backend.port").writeText(value)
            assertNull(store().read("old"))
        }
        folder.resolve("backend.port").delete()
        script.writeBytes(byteArrayOf(0xff.toByte()))
        assertNull(store().read("old"))
        script.writeBytes(ByteArray(BrowserAppStore.MAX_SCRIPT_BYTES + 1))
        assertNull(store().read("old"))
        script.delete()
        java.nio.file.Files.createSymbolicLink(folder.resolve("alias").toPath(), good.toPath())
        assertNull(store().read("old"))
        folder.deleteRecursively()
        assertEquals("Keep", store().read("old")?.html)
    }

    @Test fun listingEnforcesRowLimitAndDefersScriptReadsUntilOpen() {
        repeat(BrowserAppStore.MAX_APPS + 5) { index ->
            val folder = File(directory, "app-$index").apply { mkdirs() }
            folder.resolve("index.html").writeText("page")
            folder.resolve("title.txt").writeText("Folder $index\n")
            folder.resolve("start.sh").writeBytes(byteArrayOf(0xff.toByte()))
        }
        val rows = store().list()
        assertEquals(BrowserAppStore.MAX_APPS, rows.size)
        for (row in rows) {
            assertEquals("Folder " + row.id.removePrefix("app-"), row.title)
            assertNull(store().read(row.id))
        }
    }

    @Test fun exportStagesOnlyPortableLegacyContentAndKeepsSourceBytes() {
        store().put("shadow", "Old", "Old HTML")
        directory.resolve("shadow").mkdir()
        val old = directory.resolve("notes.site")
        java.io.DataOutputStream(old.outputStream()).use { stream ->
            stream.writeInt(1)
            for (value in listOf("My notes", "<p>柑橘</p>")) {
                val bytes = value.toByteArray()
                stream.writeInt(bytes.size)
                stream.write(bytes)
            }
        }
        val original = old.readBytes()
        val apps = temporary.newFolder("export").resolve("apps")
        store().exportLegacyApps(apps)
        assertEquals(listOf("notes"), apps.list()!!.toList())
        val notes = apps.resolve("notes")
        assertEquals(setOf("title.txt", "index.html"), notes.list()!!.toSet())
        assertEquals("My notes", notes.resolve("title.txt").readText())
        assertEquals("<p>柑橘</p>", notes.resolve("index.html").readText())
        assertArrayEquals(original, old.readBytes())
        notes.resolve("index.html").writeText("Already staged")
        store().exportLegacyApps(apps)
        assertEquals("Already staged", notes.resolve("index.html").readText())
    }

    @Test fun exportRejectsCorruptRecordAndUnsafeStage() {
        store().put("notes", "Notes", "data")
        assertThrows(IllegalArgumentException::class.java) { store().exportLegacyApps(directory) }
        val stage = temporary.newFolder("stage")
        java.nio.file.Files.createSymbolicLink(stage.resolve("notes").toPath(), directory.toPath())
        assertThrows(java.io.IOException::class.java) { store().exportLegacyApps(stage) }
        assertFalse(directory.resolve("index.html").exists())
        stage.resolve("notes").delete()
        directory.resolve("notes.site").appendText("trailing")
        assertThrows(java.io.IOException::class.java) { store().exportLegacyApps(stage) }
        assertTrue(stage.list()!!.isEmpty())
    }

    @Test fun fullRestoreCanRetireAndRollBackLegacyRecordsAcrossRetries() {
        val pending = temporary.newFolder("transaction")
        val old = store().put("old", "Legacy", "exact HTML")
        val folder = directory.resolve("current").apply { mkdir() }
        folder.resolve("index.html").writeText("current")
        val current = requireNotNull(store().read("current")).originId
        store().rollbackLegacyFullRestore(pending)
        repeat(2) { store().stageLegacyForFullRestore(pending) }
        assertNull(store().read("old"))
        assertEquals(current, store().read("current")?.originId)
        assertTrue(pending.resolve("previous-browser-sites/old.site").isFile)
        repeat(2) { store().rollbackLegacyFullRestore(pending) }
        assertEquals(old.originId, store().read("old")?.originId)
        assertEquals("exact HTML", store().read("old")?.html)
    }

    @Test fun restoreLockSpansNestedStagingRollbackAndReaderAdmission() {
        val writer = store()
        writer.put("notes", "Notes", "hello")
        val pending = temporary.newFolder("control-settings-restore")
        val marker = pending.resolve("rollback")
        val reader = Executors.newSingleThreadExecutor()
        try {
            lateinit var read: java.util.concurrent.Future<BrowserApp?>
            writer.withFullRestoreLock {
                marker.createNewFile()
                writer.stageLegacyForFullRestore(pending)
                val started = java.util.concurrent.CountDownLatch(1)
                read = reader.submit(Callable { started.countDown(); store().read("notes") })
                started.await()
                writer.withFullRestoreLock { writer.rollbackLegacyFullRestore(pending) }
                assertFalse(read.isDone)
                marker.delete()
            }
            assertEquals("hello", read.get()?.html)
            marker.createNewFile()
            assertThrows(java.io.IOException::class.java) { store().list() }
            assertThrows(java.io.IOException::class.java) { store().read("notes") }
            writer.withFullRestoreLock { marker.delete() }
            assertEquals("hello", store().read("notes")?.html)
        } finally {
            reader.shutdownNow()
        }
    }
}

class BrowserDownloadCancellationTest {
    @Test
    fun cancellingWhileHeadersAreStalledClosesSocketAndUnblocksNextTransfer() {
        cancelStalledTransfer(sendBodyPrefix = false)
    }

    @Test
    fun cancellingWhileBodyIsStalledDiscardsPartialFileBeforeNextTransferRuns() {
        cancelStalledTransfer(sendBodyPrefix = true)
    }

    private fun cancelStalledTransfer(sendBodyPrefix: Boolean) {
        StallServer(sendBodyPrefix).use { server ->
            val worker = Executors.newSingleThreadExecutor()
            val cancellation = BrowserDownloadCancellation()
            val transfer = BrowserDownloadTransfer(
                cleartextAllowed = { it == "127.0.0.1" },
                cookiesEnabled = { false },
                cookieFor = { error("fixture must remain unauthenticated") },
            )
            val partial = Destination()
            val following = Destination()
            val bodyStarted = CountDownLatch(1)
            try {
                val stalled = worker.submit<Throwable?> {
                    runCatching {
                        transfer.copy(server.request("stall"), cancellation, {
                            partial.created = true
                            partial
                        }) { copied, _ -> if (copied > 0) bodyStarted.countDown() }
                    }.exceptionOrNull()
                }
                assertTrue(server.requestReceived.await(10, SECONDS))
                if (sendBodyPrefix) assertTrue(bodyStarted.await(10, SECONDS))
                assertFalse(stalled.isDone)
                val queued = worker.submit {
                    assertEquals(sendBodyPrefix, partial.discarded)
                    assertFalse(partial.published)
                    transfer.copy(server.request("next"), BrowserDownloadCancellation(), { following }) { _, _ -> }
                }
                // The peer sends no further bytes and waits for us to close the first connection.
                assertTrue(cancellation.cancel())
                assertTrue(stalled.get(5, SECONDS) is BrowserDownloadCancelled)
                queued.get(5, SECONDS)
                server.completed.get(5, SECONDS)
                assertEquals(sendBodyPrefix, partial.created)
                assertEquals(if (sendBodyPrefix) "abc" else "", partial.bytes.toString("UTF-8"))
                assertTrue(following.published)
                assertEquals("done", following.bytes.toString("UTF-8"))
            } finally {
                cancellation.cancel()
                worker.shutdownNow()
            }
        }
    }

    private class Destination : BrowserDownloadDestination {
        val bytes = ByteArrayOutputStream()
        var created = false
        var discarded = false
        var published = false

        override fun open(): OutputStream = bytes
        override fun publish() { published = true }
        override fun discard(): Boolean {
            discarded = true
            return true
        }
    }

    private class StallServer(sendBodyPrefix: Boolean) : Closeable {
        private val listener = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
            .apply { soTimeout = 10_000 }
        private val active = AtomicReference<Socket?>(null)
        private val executor = Executors.newSingleThreadExecutor()
        val requestReceived = CountDownLatch(1)
        val completed = executor.submit {
            serve("/stall") { socket, input ->
                if (sendBodyPrefix) writeResponse(socket, 32, "abc")
                requestReceived.countDown()
                try {
                    assertEquals(-1, input.read())
                } catch (_: SocketException) {
                    // A TCP reset also proves the client closed its stalled connection.
                }
            }
            serve("/next") { socket, _ -> writeResponse(socket, 4, "done") }
        }

        fun request(path: String): BrowserDownloadRequest {
            val origin = "http://127.0.0.1:" + listener.localPort
            return requireNotNull(BrowserDownloadRequest.from(
                "$origin/$path", null, null, "application/octet-stream", origin,
            ))
        }

        private fun serve(path: String, handle: (Socket, BufferedReader) -> Unit) {
            listener.accept().use { socket ->
                active.set(socket)
                socket.soTimeout = 10_000
                val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                assertEquals("GET $path HTTP/1.1", input.readLine())
                do {
                    val header = requireNotNull(input.readLine())
                    assertFalse(header.startsWith("Cookie:", ignoreCase = true))
                } while (header.isNotEmpty())
                handle(socket, input)
            }
        }

        private fun writeResponse(socket: Socket, length: Int, data: String) {
            val response = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Length: $length\r\nConnection: close\r\n\r\n$data"
            socket.getOutputStream().apply {
                write(response.toByteArray(Charsets.US_ASCII))
                flush()
            }
        }

        override fun close() {
            listener.close()
            active.get()?.close()
            executor.shutdownNow()
        }
    }
}

class BrowserDownloadConfirmationDocumentTest {
    @Test
    fun confirmationAfterFullscreenExitRequiresTheSameTabPageAndNavigation() {
        data class Owner(val id: Int)
        val url = "https://example.test/player"
        val document = BrowserDownloadConfirmationDocument(Owner(1), Owner(2), url, url, 7L, 3L)

        assertTrue(document.matches(document.copy()))
        assertFalse(document.matches(document.copy(tab = Owner(1))))
        assertFalse(document.matches(document.copy(page = Owner(2))))
        assertFalse(document.matches(document.copy(url = "$url#changed")))
        assertFalse(document.matches(document.copy(address = "$url?changed")))
        assertFalse(document.matches(document.copy(operation = 8L)))
        assertFalse(document.matches(document.copy(generation = 4L)))
    }

    @Test
    fun navigationReportedByTheFullscreenExitCallbackInvalidatesTheConfirmation() {
        val tab = Any()
        val page = Any()
        val address = "https://example.test/player"
        val original = BrowserDownloadConfirmationDocument(tab, page, address, address, 5L, 2L)
        val sameDocument = original.copy(
            generation = browserDownloadGenerationAfterNavigationStart(original.generation, sameDocument = true),
        )
        assertTrue(original.matches(sameDocument))

        var visible = original
        val session = BrowserFullscreenSession<Any> {}
        assertTrue(session.show(page, admitted = true) {
            visible = visible.copy(
                generation = browserDownloadGenerationAfterNavigationStart(visible.generation, sameDocument = false),
            )
        })

        assertTrue(session.dismiss(page))
        assertTrue(original.matches(visible.copy(generation = original.generation)))
        assertFalse(original.matches(visible))
    }
}

class UserscriptStorageTest {
    @Test fun persistedRowsKeepAreasAndCollectionsSeparate() {
        var disk = "{}"
        fun request(json: String) = ScriptRows(org.json.JSONObject(disk)) { disk = it; true }
            .request(org.json.JSONObject(json))
        for (scope in listOf("area:kv", "area:indexedDB,collection:b", "area:indexedDB,collection:a")) {
            request("{op:put,$scope,key:x,value:'[1]'}")
        }
        request("{op:put,area:files,key:x,encoding:base64,value:'AA=='}")
        assertEquals(10, request("{op:usage}").getInt("bytes"))
        val page = request("{op:list,area:indexedDB,limit:1}")
        val first = page.getJSONArray("items").getJSONObject(0)
        assertEquals("a", first.getString("collection"))
        assertFalse(first.has("value"))
        val cursor = org.json.JSONObject.quote(page.getString("nextCursor"))
        val last = request("{op:list,area:indexedDB,cursor:$cursor}")
        assertEquals("b", last.getJSONArray("items").getJSONObject(0).getString("collection"))
        assertTrue(last.isNull("nextCursor"))
        assertTrue(request("{op:delete,area:kv,key:x}").getBoolean("deleted"))
        assertFalse(request("{op:get,area:kv,key:x}").getBoolean("found"))
        assertEquals("AA==", request("{op:get,area:files,key:x}").getJSONObject("item").getString("value"))
    }
}
