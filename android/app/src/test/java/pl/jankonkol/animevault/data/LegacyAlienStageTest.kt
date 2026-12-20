package pl.jankonkol.animevault.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.crypto.Avs1Crypto

class LegacyAlienStageTest {
    @get:Rule val folder = TemporaryFolder()
    private val legacy = LibraryEntry("local", "Alien Stage",
        watchPageURL = "https://www.youtube.com/watch?v=qQlVtAiFARI")
    private val key = ByteArray(32)

    @Test fun exactMarkerOnly() {
        listOf(legacy.copy(title = "Alien Stage II"), legacy.copy(watchPageURL = null),
            legacy.copy(watchPageURL = legacy.watchPageURL + "&other"),
            legacy.copy(malId = 123L)).forEach { assertSame(it, it.withLegacyAlienStageId()) }
    }

    @Test fun savedViewAndFreshMacEditLeaveFrozenBytesIntact() {
        val file = folder.newFile()
        val bundle = vaultJson.encodeToString(HubBundlePayload(libraryEntries = listOf(legacy)))
        file.writeText("""{"bundle":$bundle,"macPayload":true}""")
        val before = file.readText()
        val repo = LocalVaultRepository(file)
        assertEquals(legacy.copy(malId = 55255L), repo.views.value.bundle.libraryEntries.single())
        assertEquals(before, file.readText())
        assertNull(repo.prepareDelta(key))
        assertTrue(repo.setScore("local", 8))
        val frozen = repo.prepareDelta(key)!!
        val opened = Avs1Crypto.open(key, frozen.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val json = vaultJson.parseToJsonElement(opened.payload.decodeToString()).jsonObject
        for (field in listOf("libraryMutations", "fieldPatches")) {
            assertEquals(55255L, json.getValue(field).jsonArray.single().jsonObject.getValue("malID").jsonPrimitive.long)
        }
        val reopened = LocalVaultRepository(file)
        assertTrue(reopened.setScore("local", 9))
        assertArrayEquals(frozen.envelope(), reopened.prepareDelta(key)!!.envelope())
    }

    @Test fun queuedNativeAdditionAndPatch() {
        val file = folder.newFile()
        val queued = ClientDeltaPayload(libraryAdditions = listOf(legacy),
            fieldPatches = listOf(LibraryFieldPatch("local", null, 0u, 1, score = 7)))
        file.writeText("""{"pending":[${vaultJson.encodeToString(queued)}]}""")
        val repo = LocalVaultRepository(file)
        assertEquals(55255L, repo.views.value.bundle.libraryEntries.single().malId)
        val opened = Avs1Crypto.open(key, repo.prepareDelta(key)!!.envelope(), Avs1Crypto.Kind.CLIENT_DELTA)
        val delta = vaultJson.decodeFromString<ClientDeltaPayload>(opened.payload.decodeToString())
        assertEquals(55255L, delta.libraryAdditions.single().malId)
        assertEquals(55255L, delta.fieldPatches.single().malId)
    }
}
