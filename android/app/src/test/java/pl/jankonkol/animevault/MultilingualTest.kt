package pl.jankonkol.animevault

import org.junit.Assert.*
import org.junit.Test
import pl.jankonkol.animevault.ui.matchingModel
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.indexDocument

class MultilingualTest {
    @Test fun rejectsMixedAndUnknownModelFiles() {
        val model="f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193"
        val vocab="0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39"
        val mini="66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc"
        val miniVocab="b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441"
        assertTrue(matchingModel(mini,miniVocab))
        assertFalse(matchingModel(model,miniVocab))
        assertFalse(matchingModel(mini,vocab))
        assertTrue(matchingModel(model,vocab))
        assertFalse(matchingModel(model,"51947676cae1f991fa51c6b9a24e14ee5460e5f0b9f692f13bb3159829d1592a"))
        assertFalse(matchingModel("0".repeat(64),vocab))
    }

    @Test fun kanaVoicingSurvivesButLatinAndWidthFold() {
        assertEquals("lodz", normalizeSearch("ŁÓDŹ"))
        assertEquals("ガラス",normalizeSearch("ｶﾞﾗｽ"))
        assertNotEquals(normalizeSearch("カラス"),normalizeSearch("ガラス"))
        val engine=LibrarySearchEngine(listOf(LibraryEntry("1","Glass",alternateTitles=listOf("ガラス")),
            LibraryEntry("2","Crow",alternateTitles=listOf("カラス"))))
        assertEquals("1",engine.search("ｶﾞﾗｽ").entries.single().id)
        engine.close()
    }

    @Test fun includesBothDescriptionsAndAlternateTitles() {
        val text=indexDocument(LibraryEntry("1","Secret",synopsisPl="ł".repeat(300),englishSynopsis="Red river",
            alternateTitles=listOf("秘密"),romajiTitle="Himitsu"))
        assertTrue(text.endsWith("Red river"))
        assertTrue(indexDocument(LibraryEntry("2","Secret",alternateTitles=listOf("秘密"),
            romajiTitle="Himitsu")).contains("Himitsu 秘密"))
        assertEquals(255,text.count { it=='ł' })
    }
}
