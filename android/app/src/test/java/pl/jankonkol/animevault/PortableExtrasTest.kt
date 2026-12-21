package pl.jankonkol.animevault

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.data.*

class PortableExtrasTest {
    private val row = LibraryEntry("a", "Fixture")
    private val legacy = """[{"id":"a","title":"Fixture","malId":null,"status":"interested","episodesWatched":0,"totalEpisodes":null,"score":null,"notes":null,"year":null,"lastModified":null,"releaseDate":null,"season":null,"isUnreleased":null,"airedEpisodes":null}]"""

    private fun inner(json: String): ByteArray {
        val body = json.encodeToByteArray()
        return "AVLIB01\n".encodeToByteArray() + MessageDigest.getInstance("SHA-256").digest(body) + body
    }

    private fun reopen(bytes: ByteArray): PortableLibrary.Preview {
        val password = "synthetic-restore-42".toCharArray()
        return try {
            val sealed = EncryptedPortable.seal(bytes, password)
            EncryptedPortable.open(sealed.inputStream(), password)
        } finally {
            password.fill('\u0000')
        }
    }

    @Test fun oldArrayKeepsItsBytesAndMissingExtrasStayNull() {
        val original = inner(legacy)
        assertArrayEquals(original, PortableLibrary.encode(listOf(row)))
        val preview = reopen(original)
        assertEquals(listOf(row), preview.rows)
        assertNull(preview.extras)
    }

    @Test fun extrasSurviveEncryptedBackupWithoutProviderFields() {
        val extras = PortableExtras(
            tags = mapOf("a" to listOf(AnimeTag("Sport", 0), AnimeTag("空", 100))),
            weights = mapOf("G · A" to -2, "T · A" to -1, "T · B" to 1, "G · B" to 2),
            language = "ROMAJI",
        )
        val source = row.copy(coverUrl = "private-marker", tags = listOf(AnimeTag("private-marker", 50)))
        val bytes = PortableLibrary.encode(listOf(source), extras)
        assertFalse(bytes.decodeToString().contains("private-marker"))
        val preview = reopen(bytes)
        assertEquals(listOf(row), preview.rows)
        assertEquals(extras, preview.extras)
    }

    @Test fun explicitDefaultsRemainDistinctFromLegacyAbsence() {
        val defaults = PortableExtras()
        val bytes = PortableLibrary.encode(listOf(row), defaults)
        assertEquals(defaults, PortableLibrary.preview(bytes.inputStream()).extras)
        val partial = inner("""{"rows":$legacy,"extras":{"weights":{"T · X":1}}}""")
        assertEquals(defaults.copy(weights = mapOf("T · X" to 1)), PortableLibrary.preview(partial.inputStream()).extras)
    }

    @Test fun invalidExtrasCannotBeExported() {
        fun tagged(vararg tags: AnimeTag) = PortableExtras(tags = mapOf("a" to tags.toList()))
        for (invalid in listOf(
            PortableExtras(language = "AUTO"),
            PortableExtras(weights = mapOf("token" to 1)),
            PortableExtras(weights = mapOf("T · X" to 0)),
            PortableExtras(weights = mapOf("G · X" to -3)),
            PortableExtras(tags = mapOf("missing" to listOf(AnimeTag("X", 1)))),
            tagged(AnimeTag(" X", 10)),
            tagged(AnimeTag("X", -1)),
            tagged(AnimeTag("X", 101)),
            tagged(AnimeTag("X", 1), AnimeTag("X", 2)),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                PortableLibrary.encode(listOf(row), invalid)
            }
        }
    }

    @Test fun validChecksumDoesNotAdmitDuplicateKeysOrUnknownFields() {
        for (extras in listOf(
            """{"weights":{"T · A":1,"T · A":2}}""",
            """{"tags":{"a":[],"a":[]}}""",
            """{"tags":{"a":[{"name":"A","rank":0,"key":true}]}}""",
            """{"language":"ROMAJI","language":"ENGLISH"}""",
            """{"pairing":{}}""",
        )) {
            val file = inner("""{"rows":$legacy,"extras":$extras}""")
            assertThrows(IllegalArgumentException::class.java) {
                PortableLibrary.preview(file.inputStream())
            }
        }
    }
}
