package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.encodeToString
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class MigrationSafTest : InstrumentationTestCase() {
    private val ctx get() = instrumentation.targetContext
    private val target get() = ctx.migrationProfile().filesDir.resolve("vault-state.json")
    private val weights = mapOf("G · Adventure" to 2,"T · Travel" to -1)
    private fun tags(i: Int) = listOf(AnimeTag("Local $i",i%100+1),AnimeTag("Favourite",89))
    private fun rows()=(1..1000).map {
        LibraryEntry("s-$it","Item $it",it.toLong(),score=it%10+1,episodesWatched=it%12,tags=tags(it))
    }
    fun testPrepare() {
        check(ctx.packageName.endsWith(".source.lab") || ctx.packageName.endsWith(".target.lab"))
        val run=UUID.randomUUID().toString()
        check(ctx.filesDir.resolve(run).mkdir())
        ctx.filesDir.resolve("migration-run").writeText(run)
        if(ctx.packageName.endsWith(".source.lab")) {
            val payload=vaultJson.encodeToString(HubBundlePayload(libraryEntries=rows()))
            target.writeText("""{"deviceId":"synthetic-source","bundle":$payload}""")
            check(ctx.getSharedPreferences("discovery",0).edit().putString("weights",vaultJson.encodeToString(weights)).commit())
            check(ctx.getSharedPreferences("appearance",0).edit().putString("title_language","ROMAJI").commit())
            LocalVaultRepository(target).approveTag("s-1",SuggestedTag.MUSIC)
        } else testEmpty()
    }
    fun testEmpty() {
        check(ctx.packageName.endsWith(".target.lab") && !target.exists())
        check(PairingStore(ctx).load()==null)
        check(LocalVaultRepository(target).views.value.importedWeights==null)
    }
    private fun verify(repo: LocalVaultRepository) {
        val v=repo.views.value
        check(v.importedLanguage=="ROMAJI" && v.importedWeights==weights)
        check(v.bundle.libraryEntries.size==1000 && v.bundle.libraryEntries.distinctBy { it.malId }.size==1000)
        for (row in v.bundle.libraryEntries) {
            val n=checkNotNull(row.malId).toInt()
            check(row.score==n%10+1)
            check(row.tags==if(n==1) tags(n)+AnimeTag("Muzyka",100) else tags(n))
        }
    }
    fun testReconcile() {
        check(ctx.packageName.endsWith(".target.lab") && PairingStore(ctx).load()==null)
        val b=LocalVaultRepository(target)
        verify(b)
        check(b.views.value.awaitingPairing)
        val f=VaultJourneyTest()
        val hub=f.Transport().apply {
            online=true
            snapshot=HubBundlePayload(libraryEntries=rows().map {
                it.copy(id="canonical-${it.malId}",tags=emptyList(),score=null,episodesWatched=0)
            })
        }
        hub.client(b).sync(f.credentials)
        val review=checkNotNull(b.views.value.migration)
        b.resolveMigration(review,review.conflicts.toSet())
        hub.online=false
        try { hub.client(b).sync(f.credentials,false); error("Expected offline") }
        catch (_: IOException) { check(hub.posted.isNotEmpty() && hub.uploads==0) }
        val retry=hub.posted
        hub.online=true
        repeat(3) {
            val client=LocalVaultRepository(target)
            hub.client(client).sync(f.credentials)
            val reopened=LocalVaultRepository(target)
            verify(reopened)
            check(!reopened.views.value.hasSendableChanges)
            check(hub.snapshot.libraryEntries.all { it.score==it.malId!!.toInt()%10+1 })
        }
        check(hub.uploads==10 && retry.contentEquals(hub.firstUpload))
        val data=exportProfile(ctx,LocalVaultRepository(target))
        val extras=checkNotNull(PortableLibrary.preview(data.inputStream()).extras)
        check(extras.weights==weights && extras.language=="ROMAJI" && extras.tags.size==1000)
        instrumentation.sendStatus(2,android.os.Bundle().apply {
            putString("stream","SAF PASS rows=1000 manual=2000 approved=1 scores=1000 preferences=3 sync=3 retry=identical\n")
        })
    }
}
