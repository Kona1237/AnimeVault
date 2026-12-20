package pl.jankonkol.animevault

import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.HubConnection
import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.LocalVaultRepository
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory

class HubTlsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun sendsBearerOnlyToVerifiedTlsPeerAndRejectsRedirectToHttp() {
        val accepted = AtomicInteger()
        val cleartextRequests = AtomicInteger()
        val clear = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") {
                cleartextRequests.incrementAndGet()
                it.sendResponseHeaders(204, -1)
                it.close()
            }
            start()
        }
        try {
            val (serverTls, clientTls) = fixtureContexts()
            val secure = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            try {
                secure.httpsConfigurator = HttpsConfigurator(serverTls)
                secure.createContext("/v1/health") { exchange ->
                    exchange.use {
                        val ordinal = accepted.incrementAndGet()
                        if (exchange.requestHeaders.getFirst("Authorization") != "Bearer synthetic-tls-token") {
                            exchange.sendResponseHeaders(401, -1)
                        } else if (ordinal == 1) {
                            val body = """{"status":"ok","role":"hub","latestSequence":0}""".encodeToByteArray()
                            exchange.sendResponseHeaders(200, body.size.toLong())
                            exchange.responseBody.write(body)
                        } else {
                            exchange.responseHeaders.set("Location", "http://127.0.0.1:${clear.address.port}/")
                            exchange.sendResponseHeaders(302, -1)
                        }
                    }
                }
                secure.start()

                val repo = LocalVaultRepository(folder.root.resolve("vault"))
                val credentials = HubConnection.fromInput(
                    "https://localhost:${secure.address.port}", "synthetic-tls-token", "ab".repeat(32),
                )
                assertThrows(SSLHandshakeException::class.java) { HubSyncClient(repo).health(credentials) }
                assertEquals(0, accepted.get())

                val client = HubSyncClient(repo, connect = { url ->
                    (url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection).apply {
                        sslSocketFactory = clientTls.socketFactory
                    }
                })
                val wrongHost = HubConnection.fromInput(
                    "https://127.0.0.1:${secure.address.port}", "synthetic-tls-token", "ab".repeat(32),
                )
                assertThrows(IOException::class.java) { client.health(wrongHost) }
                assertEquals(0, accepted.get())
                assertEquals(0uL, client.health(credentials).latestSequence)
                val redirect = assertThrows(HubSyncClient.HttpFailure::class.java) { client.health(credentials) }
                assertEquals(302, redirect.status)
                assertEquals(2, accepted.get())
                assertEquals(0, cleartextRequests.get())
            } finally {
                secure.stop(0)
            }
        } finally {
            clear.stop(0)
        }
    }

    private fun fixtureContexts(): Pair<SSLContext, SSLContext> {
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
        val store = folder.root.resolve("fixture.p12")
        val password = "fixture-only"
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "fixture", "-keyalg", "EC", "-dname", "CN=localhost",
            "-ext", "SAN=DNS:localhost", "-validity", "1", "-storetype", "PKCS12",
            "-keystore", store.path, "-storepass", password,
        ).redirectErrorStream(true).redirectOutput(folder.root.resolve("keytool.log")).start()
        try {
            check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) { "TLS fixture generation failed" }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
        val serverStore = KeyStore.getInstance("PKCS12").apply {
            store.inputStream().use { load(it, password.toCharArray()) }
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(serverStore, password.toCharArray())
        }
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("fixture", serverStore.getCertificate("fixture"))
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(trustStore)
        }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) } to
            SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
    }
}
