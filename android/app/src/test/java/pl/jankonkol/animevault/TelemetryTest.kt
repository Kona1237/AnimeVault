package pl.jankonkol.animevault

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.*

class TelemetryTest {
    @get:Rule val folder = TemporaryFolder()
    private val probes = listOf(
        "test@example.invalid",
        "TEST_FAKE_TOKEN_NOT_REAL",
        listOf("", "Users", "TEST_FAKE_USER").joinToString("/"),
        "test-host.invalid"
    )
    private val fields = setOf("ts", "event", "module", "status", "error_code", "duration_ms",
        "cpu_ms", "peak_rss", "dropped", "session_id")

    @After fun reset() = Telemetry.stop()

    private fun scan(root: File): List<JsonObject> {
        val dir = root.resolve("telemetry")
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.toPath())))
        val files = dir.listFiles()!!
        assertTrue(files.size in 1..3)
        return files.flatMap { file ->
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
            assertEquals("jsonl", file.extension)
            file.readLines().map { line ->
                assertFalse(probes.any { it in line })
                Json.parseToJsonElement(line).jsonObject.also { assertEquals(fields, it.keys) }
            }
        }
    }

    private fun drain(events: LocalEvents) {
        Telemetry.stop()
        assertTrue(events.await())
    }

    @Test fun libraryRoundTrip() {
        val root = folder.newFolder()
        val events = LocalEvents(root, resources = {
            val cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toMillis()
            val kib = ProcessBuilder("ps", "-o", "rss=", "-p", ProcessHandle.current().pid().toString())
                .start().inputStream.bufferedReader().use { it.readText().trim().toLong() }
            cpu to kib * 1024
        })
        Telemetry.installForTest(events)
        val state = root.resolve("synthetic.json")
        val first = LocalVaultRepository(state)
        assertTrue(first.addCatalogEntry(LibraryEntry("fixture", probes.joinToString(" "), status = LibraryStatus.PLANNED)))
        assertTrue(first.setScore(first.views.value.bundle.libraryEntries.single().id, 8))
        val reopened = LocalVaultRepository(state).views.value.bundle
        val engine = LibrarySearchEngine(reopened.libraryEntries)
        val entry = engine.search("example", LibraryFilters(selectedRatings = setOf(8))).entries.single()
        assertTrue(engine.search("example", LibraryFilters(selectedRatings = setOf(7))).entries.isEmpty())
        assertEquals(entry, reopened.resolveForOpen(entry))
        val bad = root.resolve("invalid.json").apply { writeText("{") }
        assertThrows(IllegalArgumentException::class.java) { LocalVaultRepository(bad) }
        drain(events)
        val rows = scan(root)
        assertTrue(rows.any { it["peak_rss"]!!.jsonPrimitive.long > 0 })
        assertTrue(rows.any { it["event"]!!.jsonPrimitive.content == "READ" && it["status"]!!.jsonPrimitive.content == "ERROR" })
        assertTrue(rows.map { it["event"]!!.jsonPrimitive.content }.containsAll(listOf("READ","SAVE","SEARCH","FILTER","OPEN")))
        System.getenv("AV_VERIFY_OUTPUT")?.let { output ->
            val target = File(output, "telemetry").toPath()
            val source = root.resolve("telemetry").toPath()
            Files.copy(source, target, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
            for (file in source.toFile().listFiles()!!) {
                Files.copy(file.toPath(), target.resolve(file.name), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
    }

    @Test fun privacyAndRotation() {
        val root = folder.newFolder()
        repeat(5) {
            val events = LocalEvents(root, limit = 1024, resources = { 1L to 1024L })
            Telemetry.installForTest(events)
            assertThrows(IOException::class.java) {
                Telemetry.trace(Event.SYNC) { throw IOException(probes.joinToString()) }
            }
            LibrarySearchEngine(emptyList()).search(probes.joinToString())
            drain(events)
            val rows = scan(root)
            assertTrue(rows.any { row -> row["error_code"]!!.jsonPrimitive.content == "IO" })
            assertTrue(root.resolve("telemetry").listFiles()!!.all { file -> file.length() <= 1024 })
        }
        assertEquals(3, root.resolve("telemetry").listFiles()!!.size)
    }

    @Test fun successfulSearchNeverLogsQueryOrMatchingEntryAcrossRotations() {
        val root = folder.newFolder()
        val marker = java.util.UUID.randomUUID().toString()
        val queries = listOf("https://example.invalid/$marker", "content://test.invalid/$marker", "山 Łódź $marker")
        val item = LibraryEntry(marker, queries.joinToString(" "), score = 8)
        val engine = LibrarySearchEngine(listOf(item))
        for (query in queries) {
            val events = LocalEvents(root, limit = 1024, resources = { 1L to 1024L })
            Telemetry.installForTest(events)
            try {
                for (rating in listOf(7, 8)) {
                    val results = engine.search(query, LibraryFilters(selectedRatings = setOf(rating)))
                    assertEquals(if (rating == 8) listOf(item) else emptyList(), results.entries)
                }
            } finally { drain(events) }
            val rows = scan(root)
            assertTrue(rows.any { it["event"]!!.jsonPrimitive.content == "SEARCH" })
            rows.forEach { row ->
                assertFalse(listOf(marker, "https:", "content:", ".invalid", "山", "Łódź").any {
                    row.toString().contains(it, ignoreCase = true)
                })
            }
        }
        assertEquals(3, root.resolve("telemetry").listFiles()!!.size)
    }

    @Test fun privateFailureDetailsNeverEnterProductEvents() {
        val root = folder.newFolder()
        val mediaId = java.util.UUID.randomUUID().toString()
        val marker = "https://example.invalid/fixture?media=$mediaId content://test.invalid/document/$mediaId"
        val events = LocalEvents(root, limit = 1024, resources = { 1L to 1024L })
        val flows = listOf(Event.SEARCH, Event.SEMANTIC, Event.COVER_CACHE,
            Event.EXPORT, Event.IMPORT, Event.SAVE, Event.PLAYBACK)
        Telemetry.installForTest(events)
        for (flow in flows) {
            assertThrows(IOException::class.java) {
                Telemetry.trace(flow) { throw IOException(marker + probes.joinToString()) }
            }
        }
        drain(events)
        val rows = scan(root)
        assertTrue(root.resolve("telemetry").listFiles()!!.size >= 2)
        assertEquals(flows.map { it.name }.toSet(), rows.filter {
            it["error_code"]!!.jsonPrimitive.content == "IO"
        }.map { it["event"]!!.jsonPrimitive.content }.toSet())
        rows.forEach { row ->
            assertFalse(listOf(mediaId, "https:", "content:", ".invalid", "fixture").any {
                row.toString().contains(it, ignoreCase = true)
            })
        }
    }

    @Test fun cancelledSearchIsNotAnUnexpectedErrorOrSuccess() {
        val root = folder.newFolder()
        val events = LocalEvents(root, resources = { 1L to 1024L })
        Telemetry.installForTest(events)
        val job = kotlinx.coroutines.Job().apply { cancel() }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            LibrarySearchEngine(emptyList()).search(probes.first(), job = job)
        }
        drain(events)
        val row = scan(root).single { it["event"]!!.jsonPrimitive.content == "SEARCH" }
        assertEquals("CANCELLED", row["status"]!!.jsonPrimitive.content)
        assertEquals("NONE", row["error_code"]!!.jsonPrimitive.content)
    }

    @Test fun eventVocabularyAndFlush() {
        val root = folder.newFolder()
        val events = LocalEvents(root, resources = { 7L to 4096L })
        Telemetry.installForTest(events)
        for (event in Event.entries) Telemetry.trace(event) { Unit }
        Telemetry.flush()
        drain(events)
        val rows = scan(root)
        assertEquals(Event.entries.map { it.name }.toSet(), rows.map { it["event"]!!.jsonPrimitive.content }.toSet())
        assertEquals(1, rows.map { it["session_id"] }.distinct().size)
        assertTrue(rows.all { it["duration_ms"]!!.jsonPrimitive.long >= 0 })
    }

    @Test fun storageFailureIsIsolated() {
        val root = folder.newFolder()
        root.resolve("telemetry").writeText("blocked")
        val events = LocalEvents(root)
        Telemetry.installForTest(events)
        val state = root.resolve("state.json")
        assertTrue(LocalVaultRepository(state).addCatalogEntry(LibraryEntry("test", "Fixture")))
        drain(events)
        assertEquals("Fixture", LocalVaultRepository(state).views.value.bundle.libraryEntries.single().title)
        assertEquals("blocked", root.resolve("telemetry").readText())
    }

    @Test fun boundedQueueAndShortSession() {
        val root = folder.newFolder()
        val blocked = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val events = LocalEvents(root, intervalMs = 10, resources = {
            blocked.countDown()
            resumed.await(3, TimeUnit.SECONDS)
            3L to 2048L
        })
        Telemetry.installForTest(events)
        assertTrue(blocked.await(2, TimeUnit.SECONDS))
        repeat(512) { Telemetry.hit(Event.EDIT) }
        resumed.countDown()
        drain(events)
        val rows = scan(root)
        assertTrue(rows.any { it["event"]!!.jsonPrimitive.content == "SAMPLE" })
        assertTrue(rows.any { it["dropped"]!!.jsonPrimitive.long > 0 })
        assertEquals(256, rows.count { it["event"]!!.jsonPrimitive.content == "EDIT" })
    }
}
