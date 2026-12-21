package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import android.content.ContextWrapper
import java.util.UUID
import kotlinx.serialization.json.*
import pl.jankonkol.animevault.crypto.Avs1Crypto
import pl.jankonkol.animevault.data.*

class PortableSyncTest : InstrumentationTestCase() {
    fun testReconcile() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val run = UUID.randomUUID().toString()
        val dir = ctx.filesDir.resolve(run).apply { check(mkdir()) }
        val original = dir.resolve("before")
        val fresh = dir.resolve("after")
        fun identity(file: java.io.File) = Json.parseToJsonElement(file.readText()).jsonObject.getValue("deviceId").jsonPrimitive.content
        val fixture = VaultJourneyTest()
        val originalRows = (1..1000).map { LibraryEntry("source-$it","Item $it",it.toLong(),
            score=it%9+1,episodesWatched=it%8,totalEpisodes=12,notes="PrivateFixture $it") }
        val hub = fixture.Transport().apply {
            online=true
            snapshot=HubBundlePayload(libraryEntries=originalRows)
        }
        val a = LocalVaultRepository(original)
        hub.client(a).sync(fixture.credentials)
        val pass = UUID.randomUUID().toString()
        val backup = EncryptedPortable.seal(a.exportPortable(),pass.toCharArray())
        check(!backup.decodeToString().contains("PrivateFixture"))
        val b = LocalVaultRepository(fresh)
        b.restorePortable(EncryptedPortable.open(backup.inputStream(),pass.toCharArray()))
        val id = identity(fresh)
        check(id!=identity(original))
        check(b.views.value.awaitingPairing)
        val sandbox = object : ContextWrapper(ctx) {
            override fun getSharedPreferences(name: String, mode: Int) = ctx.getSharedPreferences(run,mode)
        }
        val pairing = PairingStore(sandbox)
        check(pairing.load()==null)
        val label = UUID.randomUUID().toString()
        val hex = fixture.credentials.masterKey.joinToString("") { "%02x".format(it) }
        val second = HubConnection.fromInput(fixture.credentials.baseUrl,label,hex)
        hub.client(b).health(second)
        pairing.save(second)
        val saved = ctx.getSharedPreferences(run,0).all.values.single().toString()
        check(label !in saved && hex !in saved && second.baseUrl !in saved)
        val connection = checkNotNull(PairingStore(sandbox).load())
        check(connection.token==label && connection.masterKey.contentEquals(second.masterKey))
        hub.snapshot=HubBundlePayload(libraryEntries=originalRows.take(950).map {
            it.copy(id="canonical-${it.malId}",score=if(it.malId==1L) null else 10,episodesWatched=10)
        })
        hub.revision++
        check(hub.client(b).sync(connection,false).uploadedBatches==0)
        hub.client(b).sync(connection)
        check(hub.uploads==0)
        val restored=LocalVaultRepository(fresh)
        val preview=checkNotNull(restored.views.value.migration)
        check(preview.conflicts.size==950 && preview.additions==50)
        restored.resolveMigration(preview,preview.conflicts.filter { it%2==1 }.toSet())
        repeat(3) {
            hub.client(LocalVaultRepository(fresh)).sync(connection)
            hub.client(LocalVaultRepository(original)).sync(fixture.credentials)
            for (file in listOf(original,fresh)) {
                val repo=LocalVaultRepository(file)
                val entries=repo.views.value.bundle.libraryEntries
                check(repo.views.value.pendingDeltaCount==0 && repo.views.value.migration==null)
                check(entries.size==1000 && entries.distinctBy { it.malId }.size==1000)
                for (entry in entries) {
                    val n=checkNotNull(entry.malId).toInt()
                    val copy=n>950 || n%2==0
                    check(entry.score==if(copy || n==1) originalRows[n-1].score else 10)
                    check(entry.episodesWatched==if(copy) n%8 else 10)
                }
            }
        }
        check(id==identity(fresh) && id==Avs1Crypto.inspect(hub.posted).deviceId)
        check(hub.snapshot.libraryEntries.size==1000)
        check(hub.uploads==6)
    }
}
