package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.jankonkol.animevault.data.migratedHubUrl

class HubOriginMigrationTest {
    @Test fun onlyExactSignedOriginCanMigrate() {
        val old = "203.0.113.1:8742"
        val target = listOf("vault.example", "ts", "net").joinToString(".")
        assertEquals("https://$target", migratedHubUrl("http://$old/", old, target))
        listOf("http://$old@evil", "http://$old/path", "http://203.0.113.2:8742", "https://$old").forEach {
            assertEquals(it, migratedHubUrl(it, old, target))
        }
        listOf("", "untrusted.example", "${testAuthority(target, "untrusted.example")}", "$target/evil").forEach {
            assertEquals("http://$old", migratedHubUrl("http://$old", old, it))
        }
    }
}
