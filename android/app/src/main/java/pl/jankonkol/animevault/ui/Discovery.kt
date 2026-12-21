package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import pl.jankonkol.animevault.data.Recommendation
import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry

internal object DiscoveryNative {
    init { System.loadLibrary("vault_discovery") }
    @JvmStatic external fun passages(path: String, fields: String): String?
    @JvmStatic external fun document(fields: String): String?
    @JvmStatic external fun topics(text: String, scores: FloatArray): IntArray?
    @JvmStatic external fun coverPlan(rows: String, status: Int): IntArray?
    @JvmStatic external fun hybridOrder(flags: IntArray): IntArray?
    @JvmStatic external fun rank(input: String): String
    @JvmStatic external fun additions(input: String): Int
    @JvmStatic external fun tokens(path: String, text: String): LongArray?
    @JvmStatic external fun cachedScore(query: FloatArray, key: String, vector: FloatArray?): Float
    @JvmStatic external fun indexOpen(path: String, model: String, key: ByteArray): Boolean
    @JvmStatic external fun indexPlan(id: String, passages: String): IntArray?
    @JvmStatic external fun indexRow(id: String, text: String, vector: FloatArray?): Boolean
    @JvmStatic external fun indexFlush(live: String?): Boolean
    @JvmStatic external fun indexMeasure(ids: String, query: FloatArray, candidate: Boolean, elapsedNs: LongArray): IntArray?
    @JvmStatic external fun indexTop(ids: String, query: FloatArray, grouped: Boolean = false): IntArray?
    @JvmStatic external fun top(scores: FloatArray): IntArray
    @JvmStatic external fun migration(input: String): IntArray?
    @JvmStatic external fun portable(bytes: ByteArray, export: Boolean): ByteArray?
    @JvmStatic external fun retryDelay(transient: Boolean, attempt: Int): Int
}

internal fun Recommendation.features() =
    (genres.map { "G · ${it.trim()}" } + tags.map { "T · ${it.name.trim()}" }).distinct()

internal data class Pick(val item: Recommendation, val explanation: String)

internal fun personalize(rows: List<Recommendation>, weights: Map<String, Int>): List<Pick> =
    Telemetry.trace(Event.RECOMMENDATIONS) {
        val request = buildJsonArray {
            add(buildJsonArray {
                for (row in rows) add(buildJsonArray {
                    add(row.matchPercent)
                    add(Json.encodeToJsonElement(row.features()))
                })
            })
            add(Json.encodeToJsonElement(weights))
        }
        Json.parseToJsonElement(DiscoveryNative.rank(request.toString())).jsonArray.map { result ->
            val values = result.jsonArray
            val row = rows[values[0].jsonPrimitive.int]
            val reasons = values[2].jsonArray.map { it.jsonPrimitive.content }
            val label = if (reasons.isEmpty()) "" else reasons.joinToString(
                prefix = "Ranking: ${values[1]} pkt · ", separator = ", "
            ) { key -> "$key (%+d)".format(weights.getValue(key) * 5) }
            Pick(row, label)
        }
    }

internal fun readWeights(raw: String): Map<String, Int> =
    runCatching { Json.decodeFromString<Map<String, Int>>(raw).filterValues { it in -2..2 && it != 0 } }
        .getOrDefault(emptyMap())

@Composable
internal fun rememberPreferences(rows: List<Recommendation>): Pair<Map<String, Int>, @Composable () -> Unit> {
    val prefs = LocalContext.current.getSharedPreferences("discovery", 0)
    val imported = LocalImportedWeights.current
    val storageKey = weightKey(imported)
    var weights by remember(imported) {
        mutableStateOf(prefs.getString(storageKey,null)?.let(::readWeights) ?: imported.orEmpty())
    }
    var open by remember { mutableStateOf(false) }
    fun save(next: Map<String, Int>) {
        weights = next
        prefs.edit { putString(storageKey, Json.encodeToString(next)) }
    }
    if (open) {
        val keys = remember(rows, weights.keys) { (rows.flatMap { it.features() } + weights.keys).distinct().sorted() }
        AlertDialog(onDismissRequest = { open = false }, title = { Text("Dopasuj rekomendacje") },
            text = {
                Column {
                    Text("G — gatunek, T — tag. Każdy stopień zmienia ranking o 5 punktów na stronie. Zmiany zapisują się automatycznie.")
                    if (keys.isEmpty()) Text("Brak gatunków i tagów w tym pakiecie.")
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(keys, key = { it }) { key ->
                            val n = weights[key] ?: 0
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(key, Modifier.weight(1f))
                                for (step in listOf(-1, 1)) {
                                    if (step > 0) Text(n.toString())
                                    TextButton(enabled = n + step in -2..2, onClick = {
                                        save(if (n + step == 0) weights - key else weights + (key to n + step))
                                    }, modifier = Modifier.width(48.dp), contentPadding = PaddingValues(0.dp)) {
                                        Text(if (step > 0) "+" else "−")
                                    }
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { save(emptyMap()) }) { Text("Wyzeruj wagi") } },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Gotowe") } })
    }
    val button: @Composable () -> Unit = {
        TextButton(onClick = { open = true }) { Text("Preferencje (${weights.size})") }
    }
    return weights to button
}
