package pl.jankonkol.animevault

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal enum class Event {
    START, READ, SAVE, SEARCH, FILTER, OPEN, EDIT, PAIR, SYNC, UPDATE, CATALOG, CALENDAR, RECOMMENDATIONS, COVER_CACHE, PLAYBACK, ALERTS, SEMANTIC, EXPORT, IMPORT, SAMPLE
}

internal enum class Failure { NONE, IO, INVALID, UNEXPECTED, CANCELLED }

internal object Telemetry {
    @Volatile private var sink: LocalEvents? = null

    @Synchronized fun start(filesDir: File) {
        if (sink == null) runCatching { sink = LocalEvents(filesDir) }
    }

    fun hit(event: Event) = record(event, Failure.NONE, 0)
    fun record(event: Event, failure: Failure, duration: Long) {
        runCatching { sink?.offer(event, failure, duration) }
    }

    inline fun <T> trace(event: Event, block: () -> T): T {
        val start = System.nanoTime()
        var failure = Failure.NONE
        try {
            return block()
        } catch (e: Throwable) {
            failure = when (e) {
                is java.util.concurrent.CancellationException -> if (event == Event.SEARCH) Failure.CANCELLED else Failure.UNEXPECTED
                is IOException -> Failure.IO
                is IllegalArgumentException -> Failure.INVALID
                else -> Failure.UNEXPECTED
            }
            throw e
        } finally {
            record(event, failure, (System.nanoTime() - start) / 1_000_000)
        }
    }

    fun flush() = hit(Event.SAMPLE)

    @Synchronized fun stop() {
        runCatching { sink?.close() }
        sink = null
    }

    @Synchronized fun installForTest(events: LocalEvents) {
        stop()
        sink = events
    }
}

internal class LocalEvents(
    root: File,
    private val limit: Int = 512 * 1024,
    private val intervalMs: Long = 30_000,
    private val resources: () -> Pair<Long, Long> = ::androidResources,
) {
    private val dir = root.toPath().resolve("telemetry")
    private val files = listOf("events.jsonl", "events.1.jsonl", "events.2.jsonl").map(dir::resolve)
    private data class Row(val ts: Instant, val event: Event, val failure: Failure, val duration: Long)
    private val queue = ArrayBlockingQueue<Row>(256)
    private val dropped = AtomicLong()
    private val done = CountDownLatch(1)
    @Volatile private var closing = false
    private val thread = Thread({ drain() }, "vault-events").apply { isDaemon = true; start() }

    // Only closed types cross the queue boundary. No strings, maps or exceptions.
    @Synchronized fun offer(event: Event, failure: Failure, duration: Long): Boolean {
        if (closing || duration < 0 || !queue.offer(Row(Instant.now(), event, failure, duration))) {
            dropped.incrementAndGet()
            return false
        }
        return true
    }

    @Synchronized fun close() {
        closing = true
        queue.offer(Row(Instant.now(), Event.SAMPLE, Failure.NONE, 0))
    }
    fun await() = done.await(5, TimeUnit.SECONDS)

    private fun drain() {
        try {
            val session = UUID.randomUUID()
            var next = System.nanoTime()
            var cpu = 0L
            var peak = 0L
            while (!closing || queue.isNotEmpty()) {
                val row = queue.poll(intervalMs, TimeUnit.MILLISECONDS)
                    ?: Row(Instant.now(), Event.SAMPLE, Failure.NONE, 0)
                if (System.nanoTime() >= next || row.event == Event.SAMPLE) {
                    runCatching { resources() }.onSuccess {
                        cpu = maxOf(cpu, it.first)
                        peak = maxOf(peak, it.second)
                    }
                    next = System.nanoTime() + intervalMs * 1_000_000
                }
                val lost = dropped.getAndSet(0)
                val status = when (row.failure) {
                    Failure.NONE -> "OK"
                    Failure.CANCELLED -> "CANCELLED"
                    else -> "ERROR"
                }
                val code = if (row.failure == Failure.CANCELLED) Failure.NONE else row.failure
                val line = """{"ts":"${row.ts}","event":"${row.event}","module":"android","status":"$status","error_code":"$code","duration_ms":${row.duration},"cpu_ms":$cpu,"peak_rss":$peak,"dropped":$lost,"session_id":"$session"}""" + "\n"
                runCatching { synchronized(writeLock) { append(line.toByteArray()) } }
                    .onFailure { dropped.addAndGet(lost + 1) }
            }
        } finally {
            done.countDown()
        }
    }

    private fun append(bytes: ByteArray) {
        require(bytes.size <= limit)
        if (!Files.exists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(directoryMode))
        require(Files.isDirectory(dir, NOFOLLOW_LINKS))
        Files.setPosixFilePermissions(dir, directoryMode)
        for (file in files) if (Files.exists(file, NOFOLLOW_LINKS)) {
            require(Files.isRegularFile(file, NOFOLLOW_LINKS))
            Files.setPosixFilePermissions(file, fileMode)
        }
        val active = files.first()
        if (Files.exists(active) && Files.size(active) + bytes.size > limit) {
            if (Files.exists(files[1])) Files.move(files[1], files[2], REPLACE_EXISTING)
            Files.move(active, files[1], REPLACE_EXISTING)
        }
        if (!Files.exists(active, NOFOLLOW_LINKS)) Files.createFile(active, PosixFilePermissions.asFileAttribute(fileMode))
        Files.write(active, bytes, WRITE, APPEND, NOFOLLOW_LINKS)
    }

    companion object {
        private val writeLock = Any()
        private val directoryMode = PosixFilePermissions.fromString("rwx------")
        private val fileMode = PosixFilePermissions.fromString("rw-------")
        private fun androidResources(): Pair<Long, Long> {
            val cpu = android.os.Process.getElapsedCpuTime()
            val peak = runCatching { File("/proc/self/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("VmHWM:") }?.substringAfter(':')?.trim()
                    ?.substringBefore(' ')?.toLongOrNull() ?: 0L
            } }.getOrDefault(0L)
            return cpu to peak * 1024
        }
    }
}
