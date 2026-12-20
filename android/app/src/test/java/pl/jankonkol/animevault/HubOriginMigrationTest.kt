package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.jankonkol.animevault.data.migratedHubUrl

class HubOriginMigrationTest {
    @Test fun onlyExactSignedOriginCanMigrate() {
        val old = "100.64.0.1:8742"
        val target = "vault.example.ts.net"
        assertEquals("https://$target", migratedHubUrl("http://$old/", old, target))
        listOf("http://$old@evil", "http://$old/path", "http://100.64.0.2:8742", "https://$old").forEach {
            assertEquals(it, migratedHubUrl(it, old, target))
        }
        listOf("", "evil.org", "$target@evil.org", "$target/evil").forEach {
            assertEquals("http://$old", migratedHubUrl("http://$old", old, it))
        }
    }
}
