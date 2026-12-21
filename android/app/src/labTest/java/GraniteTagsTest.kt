package pl.jankonkol.animevault
import android.test.InstrumentationTestCase
import kotlinx.coroutines.runBlocking
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.Granite

class GraniteTagsTest : InstrumentationTestCase() {
    fun testTags() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        val file = ctx.cacheDir.resolve(java.util.UUID.randomUUID().toString())
        val repo = LocalVaultRepository(file)
        val manual = AnimeTag("original",64)
        repo.addCatalogEntry(LibraryEntry("a","A",tags=listOf(manual)))
        val baseline = file.readBytes()
        val cases = ctx.assets.open("tags.tsv").bufferedReader().use { it.readLines() }.map { it.split('\t') }
        check(cases.size == 100 && cases.map { it[1] }.distinct().size == 100)
        val matrix = Array(5) { IntArray(5) }
        runBlocking {
            Granite.release(ctx,true)
            assertNull(Granite.suggest(ctx,cases.first()[1]))
            Granite.install(ctx,listOf({ ctx.assets.open("tokenizer.json") },{ ctx.assets.open("model.onnx") }))
            try {
                for ((gold,description) in cases) {
                    val predicted = checkNotNull(Granite.suggest(ctx,description))
                    matrix[SuggestedTag.valueOf(gold.uppercase()).ordinal][predicted.ordinal]++
                }
                check(file.readBytes().contentEquals(baseline))
                val selected = checkNotNull(Granite.suggest(ctx,cases.first()[1]))
                repo.approveTag(repo.views.value.bundle.libraryEntries.single().id,selected)
                assertEquals(listOf(manual,AnimeTag(selected.label,100)),LocalVaultRepository(file).views.value.bundle.libraryEntries.single().tags)
            } finally { Granite.release(ctx,true) }
        }
        val f1 = matrix.indices.map { i ->
            check(matrix[i].sum() == 20)
            2.0 * matrix[i][i] / (20 + matrix.sumOf { it[i] })
        }.average()
        instrumentation.sendStatus(2,android.os.Bundle().apply {
            putString("stream","macroF1=$f1 correct=${matrix.indices.sumOf { matrix[it][it] }} n=100\n")
        })
        check(f1 >= 0.75)
    }
}
