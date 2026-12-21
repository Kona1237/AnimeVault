package pl.jankonkol.animevault

import kotlinx.coroutines.*
import org.junit.*
import org.junit.rules.TemporaryFolder
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*
import java.security.SecureRandom

class IndexPassTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun shiftedFragmentsAreReusedAndObsoleteVectorsDisappearBeforeEncoding() = runBlocking {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val row = LibraryEntry("story:1","Story")
        val removed = LibraryEntry("removed","Story")
        val current = listOf("inserted","末尾","first")
        val old = listOf("first","obsolete","末尾")
        val vector = FloatArray(384) { 1f }
        fun reopen() = check(DiscoveryNative.indexOpen(folder.root.path,"fixture",key))
        try {
            reopen()
            indexPassages(listOf(row,removed),{Long.MAX_VALUE},{_,_->},{old}) { vector }
            reopen()
            val writes = mutableListOf<String>()
            val count = indexPassages(listOf(row),{Long.MAX_VALUE},{_,_->},{current}) {
                check(!DiscoveryNative.indexRow("1:story:1","obsolete",null))
                check(!DiscoveryNative.indexRow("0:removed","first",null))
                check(DiscoveryNative.indexRow("2:story:1","末尾",null))
                writes.add(it)
                vector
            }
            check(count == 1 && writes == listOf("inserted"))
            reopen()
            check(passagePlan(row.id,current).contentEquals(intArrayOf(3,1,2,0)))
            val fewer = listOf("末尾","first")
            check(passagePlan(row.id,fewer)[0] == 3)
            check(indexPassages(listOf(row),{Long.MAX_VALUE},{_,_->},{fewer}) {
                error("Re-encoded retained input")
            } == 0)
            reopen()
            check(passagePlan(row.id,fewer).contentEquals(intArrayOf(2,2,0)))
            check(!DiscoveryNative.indexRow("1:story:1","inserted",null))
        } finally {
            DiscoveryNative.indexOpen("","",byteArrayOf())
            key.fill(0)
        }
    }

    @Test fun fiveRestartsWithConcurrentTextAndDiskPressure() = runBlocking {
        val key=ByteArray(32).also { SecureRandom().nextBytes(it) }
        val library=List(30000) { LibraryEntry("id-$it","Item $it") }
        val search=LibrarySearchEngine(library.take(100))
        val encoded=hashSetOf<String>()
        fun reopen() = check(DiscoveryNative.indexOpen(folder.root.path,"fixture",key))
        fun vector(s: String): FloatArray {
            check(encoded.add(s))
            return FloatArray(384).apply { this[s.hashCode().and(Int.MAX_VALUE)%384]=1f }
        }
        try {
            reopen()
            try {
                indexPass(library,{0L},{_,_->},::vector)
                error("Expected storage gate")
            } catch (_: IndexSpaceException) { check(encoded.isEmpty()) }
            repeat(5) { n ->
                val checkpoint=4096*(n+1)
                val suspended=CompletableDeferred<Unit>()
                val work=launch(Dispatchers.Default) {
                    indexPass(library,{Long.MAX_VALUE},{ done,_ ->
                        if (done==checkpoint) {
                            suspended.complete(Unit)
                            awaitCancellation()
                        }
                    },::vector)
                }
                withTimeout(60000) { suspended.await() }
                check(search.search("Item 81").entries.any { it.id=="id-81" })
                work.cancelAndJoin()
                check(encoded.size==checkpoint)
                reopen()
            }
            indexPass(library,{Long.MAX_VALUE},{_,_->},::vector)
            check(encoded.size==30000)
            reopen()
            indexPass(library,{Long.MAX_VALUE},{_,_->}) { error("Recomputed committed row") }
            Unit
        } finally {
            DiscoveryNative.indexOpen("","",byteArrayOf())
            key.fill(0)
        }
    }
}
