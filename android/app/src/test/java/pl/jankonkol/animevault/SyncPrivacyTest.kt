package pl.jankonkol.animevault

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.jankonkol.animevault.data.HubConnection
import pl.jankonkol.animevault.ui.syncError

class SyncPrivacyTest {
    @Test fun parserDetailsStayPrivate() {
        for (detail in listOf("https://example.invalid/?token=test", "Wpisz poprawny token parowania. raw input")) {
            assertEquals("Dane parowania są nieprawidłowe.", syncError(IllegalArgumentException(detail)))
        }
    }

    @Test fun pairingStillShowsActionableHints() {
        fun hint(url: String, token: String) = try {
            HubConnection.fromInput(url, token, "bad")
            error("Expected invalid pairing")
        } catch (e: IllegalArgumentException) {
            syncError(e)
        }
        assertEquals("Zmień zapisany adres Hubu na zaufany adres HTTPS.", hint("http://example.invalid", "token"))
        assertEquals("Wpisz poprawny token parowania.", hint("https://example.invalid", ""))
        assertEquals("Klucz sejfu musi mieć 64 znaki szesnastkowe.", hint("https://example.invalid", "token"))
    }
}
