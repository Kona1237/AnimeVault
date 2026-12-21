package pl.jankonkol.animevault

import android.content.Context
import java.util.UUID

/** Separate runs even when another process has used the same lab installation. */
internal fun <T> withLabEvents(context: Context, expected: Event, body: () -> T): T {
    check(context.packageName == "pl.jankonkol.animevault.lab")
    val root = context.cacheDir.resolve("checked-" + UUID.randomUUID())
    check(root.mkdir())
    val events = LocalEvents(root)
    Telemetry.installForTest(events)
    val result = try { body() } finally {
        Telemetry.stop()
        check(events.await())
    }
    val files = checkNotNull(root.resolve("telemetry").listFiles())
    check(files.size in 1..3)
    check(files.any { file -> file.useLines { lines ->
        lines.any { "\"event\":\"$expected\"" in it && "\"status\":\"OK\"" in it }
    } })
    context.cacheDir.resolve("last-checked-" + expected.name).writeText(root.name)
    return result
}
