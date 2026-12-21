package pl.jankonkol.animevault

import android.app.Dialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.window.DialogWindowProvider
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import pl.jankonkol.animevault.ResumeBatch.Choice
import pl.jankonkol.animevault.data.EncryptedPortable
import pl.jankonkol.animevault.ui.BatchReviewModel

@Suppress("DEPRECATION")
@OptIn(ExperimentalComposeUiApi::class)
class ReviewLifecycleTest : InstrumentationTestCase() {
    private val context by lazy { instrumentation.targetContext }
    private val store by lazy { context.getSharedPreferences(ResumeTransfer.STORE, 0) }
    private val control by lazy { context.filesDir.resolve("review44.run") }
    private val token by lazy { control.readText().trim().also { check(ResumeNative.valid(it)) } }
    private val receipt by lazy { context.filesDir.resolve("review44-$token.receipt") }
    private val wire by lazy { context.cacheDir.resolve("updates/review44.avbatch") }
    private val secret = "Synthetic-review-only-44"
    private val remote = ResumeOptions("ja", "off", true)
    private val local = ResumeOptions("pl", "en", false)
    private val rows = 0 until 100
    private fun id(n: Int) = token.dropLast(4) + n.toString(16).padStart(4, '0')
    private fun grant(n: Int) = checkNotNull(ResumeTransfer.authorized(context, id(n), true, 7))
    private fun incoming(n: Int) = 234_567_891L + n * 79
    private fun prior(n: Int) = 123_456_789L + n * 61
    private fun keep(n: Int) = n < 30 && n % 2 == 0
    private fun mask(n: Int) = n % 8
    private fun expected(n: Int) = if (keep(n)) Choice.Keep else Choice.Import(mask(n))
    private val consent = "Zezwól na zapis i przenoszenie pozycji"
    private val open = "Importuj wiele pozycji"
    private val approve = "Zatwierdź wybrane"

    private fun seed() {
        check(!wire.exists() && !receipt.exists() && rows.none { store.contains(id(it)) })
        val plain = ByteArray(100 * EncryptedPortable.ACCESSIBLE_SIZE)
        val password = secret.toCharArray()
        try {
            for (n in rows) {
                val point = checkNotNull(ResumeNative.checkpoint(id(n), null, incoming(n), remote.encode(7)))
                point.copyInto(plain, n * EncryptedPortable.ACCESSIBLE_SIZE)
                point.fill(0)
            }
            wire.parentFile!!.mkdirs()
            check(wire.createNewFile())
            wire.writeBytes(EncryptedPortable.sealBatch(plain, password))
        } finally {
            password.fill('\u0000')
            plain.fill(0)
        }
        repeat(30) { grant(it).checkpoint(prior(it), local) }
        check(store.edit().commit())
    }

    private fun digest(): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(wire.readBytes())
        for ((key, value) in store.all.toSortedMap()) {
            hash.update(key.encodeToByteArray())
            hash.update((value as String).encodeToByteArray())
        }
        return hash.digest()
    }

    private fun checkRestart(phase: Int) {
        DataInputStream(receipt.inputStream()).use {
            check(it.readInt() == phase - 1 && it.readInt() != Process.myPid())
            val before = ByteArray(32)
            it.readFully(before)
            check(it.read() == -1 && before.contentEquals(digest()))
        }
        check(receipt.delete())
    }

    private fun record(phase: Int) {
        check(receipt.createNewFile())
        DataOutputStream(receipt.outputStream()).use {
            it.writeInt(phase)
            it.writeInt(Process.myPid())
            it.write(digest())
        }
    }

    private fun <T> main(block: () -> T): T {
        var outcome: Result<T>? = null
        instrumentation.runOnMainSync { outcome = runCatching(block) }
        return checkNotNull(outcome).getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        do {
            if (main(condition)) return
            SystemClock.sleep(32)
        } while (SystemClock.elapsedRealtime() < end)
        error("Timed out at $label")
    }

    private fun views(): List<View> {
        val found = mutableListOf<View>()
        fun walk(view: View) {
            found.add(view)
            if (view is ViewGroup) repeat(view.childCount) { walk(view.getChildAt(it)) }
        }
        WindowInspector.getGlobalWindowViews().filter { it.isShown }.forEach(::walk)
        return found
    }

    private fun nodes(): List<SemanticsNode> {
        val found = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            found.add(node)
            node.children.forEach(::walk)
        }
        views().filterIsInstance<RootForTest>().forEach { walk(it.semanticsOwner.rootSemanticsNode) }
        return found
    }

    private fun text(label: String) = nodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
    }

    private fun tagged(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun click(find: () -> SemanticsNode?) {
        await("Compose action") {
            val node = find() ?: return@await false
            if (node.config.contains(SemanticsProperties.Disabled)) return@await false
            check(node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true)
            true
        }
    }

    private fun launch(): ReviewLabActivity {
        val activity = instrumentation.startActivitySync(Intent(context, ReviewLabActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)) as ReviewLabActivity
        await("initial consent") { ReviewLabActivity.current === activity && text(consent) != null && text(approve) == null }
        return activity
    }

    private fun locked(activity: ReviewLabActivity, picks: Int) = main {
        check(activity.model.pending == null && !activity.model.saving && activity.model.result == null)
        check(text(consent) != null && text(open) == null && text(approve) == null)
        check(views().none { it is EditText } && ReviewLabActivity.selections == picks)
    }

    private fun password(activity: ReviewLabActivity, picks: Int) {
        locked(activity, picks)
        click { text(consent) }
        await("enabled") { text(open) != null }
        main { check(activity.model.pending == null && ReviewLabActivity.selections == picks) }
        click { text(open) }
        await("password") { views().filterIsInstance<EditText>().size == 1 && text("Otwórz") != null }
        main {
            check(ReviewLabActivity.selections == picks + 1 && activity.model.pending == null)
            val field = views().filterIsInstance<EditText>().single()
            check(!field.isSaveEnabled && !field.isSaveFromParentEnabled && field.text.isEmpty())
            field.setText(secret)
            check(field.text.toString() == secret)
            inspectDialog()
        }
    }

    // Inspect the entire Parcel, including nested Parcelable, SparseArray and
    // saveable-holder payloads. Do not print or persist the inspected bytes.
    private val forbidden by lazy {
        val strings = listOf(secret, token.dropLast(4), "review44.avbatch", "content://",
            "AVPOS03", "AVPOS01", "Choice.Import", "BatchReviewModel\$Draft") +
            (rows.map(::incoming) + (0 until 30).map(::prior)).flatMap {
                listOf(it.toString(), String.format(java.util.Locale.ROOT, "%d:%02d.%03d",
                    it / 60_000, it / 1000 % 60, it % 1000))
            }
        strings.flatMap { value ->
            listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).map { value.toByteArray(it) }
        } + (rows.map(::incoming) + (0 until 30).map(::prior)).flatMap { ms ->
            listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN).map {
                ByteBuffer.allocate(8).order(it).putLong(ms).array()
            }
        }
    }

    private fun inspect(state: Bundle) {
        check(!state.isEmpty)
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(state)
            val bytes = parcel.marshall()
            try {
                val raw = String(bytes, Charsets.ISO_8859_1)
                check(forbidden.none { raw.contains(String(it, Charsets.ISO_8859_1)) })
            } finally { bytes.fill(0) }
        } finally { parcel.recycle() }
    }

    private fun inspectDialog() {
        val dialogs = views().filterIsInstance<DialogWindowProvider>()
            .mapNotNull { it.window.callback as? Dialog }.distinct()
        check(dialogs.isNotEmpty())
        dialogs.forEach { inspect(it.onSaveInstanceState()) }
    }

    private fun verifyReview(draft: BatchReviewModel.Draft, count: Int) {
        val items = draft.review.items
        check(items.size == 100 && items.count { it.conflict } == 30)
        for ((n, item) in items.withIndex()) {
            check(item.id == id(n) && item.conflict == (n < 30))
            check(item.incoming == ResumeBatch.Point(incoming(n), remote))
            check(item.local == if (n < 30) ResumeBatch.Point(prior(n), local) else null)
        }
        check(draft.choices.toMap() == (0 until count).associate { id(it) to expected(it) })
    }

    private fun decide(n: Int) {
        main {
            val list = checkNotNull(tagged("batch-list"))
            check(list.config.getOrNull(SemanticsActions.ScrollToIndex)?.action?.invoke(n) == true)
        }
        val tag = if (keep(n)) "keep-$n" else "take-$n"
        click { tagged(tag) }
        if (!keep(n)) {
            if (mask(n) == 7) {
                // Three actions in the same frame must combine, even before recomposition.
                await("all options") { tagged("option-$n-4") != null }
                main {
                    val actions = listOf(1, 2, 4).map { bit ->
                        checkNotNull(tagged("option-$n-$bit")).config[SemanticsActions.OnClick]
                    }
                    actions.forEach { check(it.action?.invoke() == true) }
                }
            } else for (bit in listOf(1, 2, 4)) if (mask(n) and bit != 0) {
                val option = "option-$n-$bit"
                click { tagged(option) }
                await("option selected") {
                    tagged(option)?.config?.getOrNull(SemanticsProperties.Selected) == true
                }
            }
        }
        await("selection") {
            tagged(tag)?.config?.getOrNull(SemanticsProperties.Selected) == true &&
                ReviewLabActivity.current?.model?.pending?.choices?.get(id(n)) == expected(n)
        }
    }

    private fun rotateAll(start: ReviewLabActivity, draft: BatchReviewModel.Draft): ReviewLabActivity {
        var activity = start
        repeat(10) {
            val old = activity
            val target = main {
                inspectDialog()
                val portrait = old.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                old.requestedOrientation = if (portrait) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                if (portrait) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
            await("rotation") {
                val next = ReviewLabActivity.current
                old.isDestroyed && old.isChangingConfigurations && next != null && next !== old &&
                    next.resources.configuration.orientation == target && text(approve) != null
            }
            activity = main {
                val next = checkNotNull(ReviewLabActivity.current)
                check(next.model.pending === draft && !next.model.saving)
                verifyReview(draft, 100)
                check(text("Import • wybrano 85 • konflikty 30") != null)
                check(!checkNotNull(text(approve)).config.contains(SemanticsProperties.Disabled))
                check(ReviewLabActivity.selections == 2)
                inspect(checkNotNull(old.lastState))
                next
            }
            await("retained choice") {
                tagged("keep-0")?.config?.getOrNull(SemanticsProperties.Selected) == true
            }
        }
        return activity
    }

    private fun noWrites(block: () -> Unit) {
        fun aliases() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().toSet()
        instrumentation.waitForIdleSync()
        val before = digest()
        val keys = aliases()
        val writes = AtomicInteger()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> writes.incrementAndGet() }
        store.registerOnSharedPreferenceChangeListener(listener)
        try {
            block()
            instrumentation.waitForIdleSync()
            check(writes.get() == 0 && before.contentEquals(digest()) && keys == aliases())
        } finally { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun approveAndCheck(activity: ReviewLabActivity) {
        val before = store.all.toMap()
        click { text(approve) }
        await("commit") { activity.model.pending == null && text("Zapisano zmian: 85.") != null }
        check(rows.filter { before[id(it)] != store.getString(id(it), null) } == rows.filterNot(::keep))
        for (n in rows) {
            val original = if (n < 30) local else ResumeOptions()
            val fields = ResumeOptions(
                if (mask(n) and 1 != 0) remote.audio else original.audio,
                if (mask(n) and 2 != 0) remote.captions else original.captions,
                if (mask(n) and 4 != 0) remote.described else original.described,
            )
            check(grant(n).snapshot() == if (keep(n)) prior(n) to local else incoming(n) to fields)
        }
        main { activity.finish() }
        val edit = store.edit()
        rows.forEach { edit.remove(id(it)) }
        check(edit.commit() && wire.delete() && control.delete())
    }

    private fun privacy(dir: java.io.File, phase: Int) {
        val files = checkNotNull(dir.resolve("telemetry").listFiles())
        check(files.map { it.name }.toSet() == setOf("events.jsonl", "events.1.jsonl", "events.2.jsonl"))
        val schema = Regex("""\{"ts":"[0-9T:.Z-]+","event":"(SAMPLE|EXPORT|IMPORT|SAVE|READ|START)","module":"android","status":"OK","error_code":"NONE","duration_ms":[0-9]+,"cpu_ms":[0-9]+,"peak_rss":[0-9]+,"dropped":0,"session_id":"([a-f0-9-]{36})"\}""")
        val sessions = mutableSetOf<String>()
        val events = files.flatMap { file ->
            check(file.length() > 0)
            file.readLines().map { line ->
                val match = checkNotNull(schema.matchEntire(line))
                val session = match.groupValues[2]
                check(ResumeNative.valid(session) && !line.contains(token.dropLast(4), true))
                check(!line.contains(secret) && !line.contains("://"))
                sessions.add(session)
                match.groupValues[1]
            }
        }
        check(sessions.size == 1 && events.count { it == "IMPORT" } == 1)
        check(events.count { it == "SAVE" } == if (phase == 3) 1 else 0)
    }

    private fun phase(number: Int) {
        check(Build.VERSION.SDK_INT == 37 && context.packageName == "pl.jankonkol.animevault.lab")
        // The lab host bypasses MainActivity, so establish the normal application
        // log even on a clean installation before switching to isolated generations.
        val appEvents = LocalEvents(context.filesDir)
        Telemetry.installForTest(appEvents)
        try {
            Telemetry.trace(Event.START) {
                if (number == 0) seed() else checkRestart(number)
            }
        } finally {
            Telemetry.stop()
            check(appEvents.await())
        }
        val dir = context.cacheDir.resolve("review44-$token-$number")
        check(dir.mkdir())
        val events = LocalEvents(dir, limit = 2048)
        Telemetry.installForTest(events)
        try {
            repeat(21) { Telemetry.flush() }
            lateinit var activity: ReviewLabActivity
            noWrites {
                activity = launch()
                if (number == 0) {
                    for (probe in listOf(secret, id(99), "content://synthetic/review44.avbatch")) {
                        val nested = Bundle().apply { putBundle("child", Bundle().apply { putString("value", probe) }) }
                        check(runCatching { inspect(nested) }.exceptionOrNull() is IllegalStateException)
                    }
                    password(activity, 0)
                    val old = activity
                    main { old.recreate() }
                    await("password forgotten") {
                        old.isDestroyed && ReviewLabActivity.current != null &&
                            ReviewLabActivity.current !== old && text(consent) != null
                    }
                    activity = main {
                        inspect(checkNotNull(old.lastState))
                        checkNotNull(ReviewLabActivity.current)
                    }
                }
                password(activity, if (number == 0) 1 else 0)
                click { text("Otwórz") }
                await("preview") { activity.model.pending != null && text(approve) != null }
                val draft = main {
                    val current = checkNotNull(activity.model.pending)
                    verifyReview(current, 0)
                    check(checkNotNull(text(approve)).config.contains(SemanticsProperties.Disabled))
                    current
                }
                val count = if (number == 0 || number == 3) 100 else 2
                repeat(count, ::decide)
                main {
                    verifyReview(draft, count)
                    inspectDialog()
                }
                if (number == 0) activity = rotateAll(activity, draft)
                if (number != 3) main {
                    check(activity.model.pending === draft)
                    val state = activity.capture()
                    inspect(state)
                    if (number == 0) {
                        ReviewLabActivity.replay = Bundle(state)
                        activity.finish()
                    }
                }
                if (number == 0) {
                    await("old host closed") { activity.isDestroyed && text(approve) == null }
                    val replay = launch()
                    locked(replay, 2)
                    main { replay.finish() }
                }
            }
            if (number == 3) approveAndCheck(activity) else record(number)
        } finally {
            Telemetry.stop()
            check(events.await())
        }
        privacy(dir, number)
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "\nR44 phase=$number pid=${Process.myPid()} writesBefore=0 generations=3 privacy=OK\n")
        })
    }

    fun testRotate() = phase(0)
    fun testFirstRestart() = phase(1)
    fun testSecondRestart() = phase(2)
    fun testThirdRestart() = phase(3)
}
