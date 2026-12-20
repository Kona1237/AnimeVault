package pl.jankonkol.animevault.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.sealedBundle
import pl.jankonkol.animevault.testKey
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.system.measureNanoTime

class KnowledgeCacheCodecTest {
    @get:Rule val folder = TemporaryFolder()

    private fun payload(rows: Int) = (1..rows).joinToString(
        prefix = """{"hubDeviceID":"test-hub","profilesByMALID":{""", postfix = "}}",
    ) { id -> """"$id":{"aiSummary":"Zażółć 🌙 東京 $id","tags":["tag${id % 17}","sample"],"studio":"Studio ${id % 89}"}""" }

    @Test
    fun legacyAndCompressedBytesRoundTripWithinBounds() {
        val file = folder.newFile()
        val json = payload(500)
        val raw = json.encodeToByteArray()
        file.writeBytes(raw)
        assertEquals(json, KnowledgeCacheCodec.read(file, raw.size))
        assertThrows(IOException::class.java) { KnowledgeCacheCodec.read(file, raw.size - 1) }
        assertThrows(IOException::class.java) { KnowledgeCacheCodec.encode(json, raw.size - 1) }
        assertArrayEquals("{}".encodeToByteArray(), KnowledgeCacheCodec.encode("{}"))
        val packed = KnowledgeCacheCodec.encode(json, raw.size)
        assertTrue(packed.size < raw.size)
        file.writeBytes(packed)
        assertArrayEquals(raw, KnowledgeCacheCodec.read(file, raw.size).encodeToByteArray())
        assertThrows(IOException::class.java) { KnowledgeCacheCodec.read(file, raw.size - 1) }
        for (invalid in listOf(
            packed.copyOf(packed.size - 1), packed + 0.toByte(),
            packed.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() },
            packed.clone().apply { ByteBuffer.wrap(this).putInt(4, raw.size - 1) },
            packed.clone().apply { ByteBuffer.wrap(this).putInt(4, raw.size + 1) },
            packed.clone().apply { ByteBuffer.wrap(this).putInt(4, Int.MAX_VALUE) },
        )) {
            file.writeBytes(invalid)
            assertThrows(IOException::class.java) { KnowledgeCacheCodec.read(file) }
        }
    }

    @Test
    fun corruptCacheAndFailedReplacementLeavePendingAndInFlightIntact() {
        val state = folder.root.resolve("vault-state.json")
        val cache = folder.root.resolve("knowledge-pack.json")
        val repo = LocalVaultRepository(state)
        repo.mergeBundle(testKey, sealedBundle(1u))
        assertTrue(repo.setStatus("fixture-a", LibraryStatus.COMPLETED))
        val delta = requireNotNull(repo.prepareDelta(testKey))
        val before = state.readBytes()
        fun merge(sequence: ULong) = repo.mergeKnowledgePack(
            testKey, Avs1Crypto.seal(testKey,
                Avs1Crypto.Header(Avs1Crypto.Kind.KNOWLEDGE_PACK, sequence, 1700000000u, "test-hub"),
                payload(200).encodeToByteArray()),
            LocalVaultRepository.BundleCache("https://fixture.invalid", null, 123),
        )
        assertTrue(merge(1u))
        val packed = cache.readBytes()
        assertTrue(packed.size < 4096)
        val deferred = LocalVaultRepository(state, deferKnowledge = true)
        deferred.loadCachedKnowledge()
        assertEquals(1uL, deferred.views.value.knowledgeSequence)
        cache.writeText(KnowledgeCacheCodec.read(cache))
        assertEquals(1uL, LocalVaultRepository(state).views.value.knowledgeSequence)
        cache.writeBytes(packed.copyOf(packed.size - 2))
        val restored = LocalVaultRepository(state)
        assertNull(restored.views.value.knowledgeSequence)
        assertEquals(1, restored.views.value.pendingDeltaCount)
        assertEquals(delta, restored.prepareDelta(testKey))
        assertTrue(cache.delete() && cache.mkdir())
        val sentinel = cache.resolve("keep").apply { writeText("keep") }
        assertThrows(IOException::class.java) { merge(2u) }
        assertEquals("keep", sentinel.readText())
        assertEquals(1uL, repo.views.value.knowledgeSequence)
        assertFalse(folder.root.listFiles()!!.any { it.extension == "tmp" })
        assertArrayEquals(before, state.readBytes())
        assertEquals(delta, LocalVaultRepository(state).prepareDelta(testKey))
    }

    @Test
    fun syntheticFileMeasurements() {
        val json = payload(12000)
        val file = folder.newFile()
        val rawSize = json.encodeToByteArray().size
        val samples = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        val reads = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        val sizes = LongArray(2)
        repeat(11) { round ->
            for (mode in listOf(round % 2, 1 - round % 2)) {
                val write = measureNanoTime {
                    val bytes = if (mode == 0) json.encodeToByteArray() else KnowledgeCacheCodec.encode(json)
                    val temp = File.createTempFile("vault-", ".tmp", folder.root)
                    temp.outputStream().use { it.write(bytes); it.fd.sync() }
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    FileChannel.open(folder.root.toPath(), StandardOpenOption.READ).use { it.force(true) }
                }
                sizes[mode] = file.length()
                val restored: String
                val read = measureNanoTime {
                    restored = if (mode == 0) file.readText() else KnowledgeCacheCodec.read(file)
                }
                assertEquals(json, restored)
                if (round >= 2) {
                    samples[mode].add(write)
                    reads[mode].add(read)
                }
            }
        }
        assertEquals(rawSize.toLong(), sizes[0])
        assertTrue(sizes[1] < sizes[0])
        for (mode in 0..1) {
            println("mode=$mode bytes=${sizes[mode]} medianWriteNs=${samples[mode].sorted()[4]} medianReadNs=${reads[mode].sorted()[4]}")
        }
    }
}
