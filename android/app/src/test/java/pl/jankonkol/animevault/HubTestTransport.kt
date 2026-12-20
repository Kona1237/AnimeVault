package pl.jankonkol.animevault

import pl.jankonkol.animevault.data.HubSyncClient
import pl.jankonkol.animevault.data.LocalVaultRepository
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.net.URLConnection

// The existing HTTP fixtures run only in JVM tests. Production has no loopback exception on Android.
internal fun openLoopbackFixture(url: URL): URLConnection {
    require(url.protocol == "https" && url.host == "127.0.0.1" && url.port > 0)
    return URI("http" + url.toExternalForm().removePrefix("https")).toURL().openConnection(Proxy.NO_PROXY)
}

internal fun testHubSyncClient(repository: LocalVaultRepository, backoff: (Long) -> Unit = Thread::sleep) =
    HubSyncClient(repository, connect = ::openLoopbackFixture, backoff = backoff)
