package pl.jankonkol.animevault

import android.os.Bundle
import android.os.Process
import android.test.InstrumentationTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pl.jankonkol.animevault.data.*
import pl.jankonkol.animevault.ui.*

class LongSynopsisTest : InstrumentationTestCase() {
    private val subjects="archivist clerk manager trainee librarian courier editor accountant publisher assistant lawyer secretary auditor guide notary registrar director typist planner intern receptionist caretaker merchant teacher student sailor musician pilot medic farmer baker guard".split(" ")
    private val objects="invoices records drawings contracts maps photos journals letters regulations articles stamps files manuscripts reports ledgers newspapers licenses calendars applications essays notes books instructions posters catalogs brochures recipes diagrams sketches certificates postcards folders".split(" ")
    private val places="attic basement cottage hotel library office store studio warehouse garage station school farm cafe lobby factory museum park stadium workshop garden kitchen lighthouse tower theater cabin castle laboratory market airport courthouse harbor".split(" ")
    private fun background(index: Int) = "A ${subjects[index%32]} sorts ${objects[index/32%32]} in the ${places[index/1024]}."
    private fun alias(i: Int) = "ガラスの城$i"
    private fun report(msg: String) = instrumentation.sendStatus(2,Bundle().apply { putString("stream",msg+"\n") })

    fun testLong() = exercise(null)

    fun testCandidates() = exercise(null, candidates = true)

    // Only the isolated lab harness arms one phase at a time. Consume the
    // request before touching the model, including before intentional death.
    fun testRecovery() {
        val ctx = instrumentation.targetContext
        check(ctx.packageName == "pl.jankonkol.animevault.lab")
        val request = ctx.cacheDir.resolve("index-recovery.request")
        if (!request.isFile) return
        val (run, phase) = request.readText().trim().split(" ")
        check(java.util.UUID.fromString(run).toString() == run)
        check(request.delete())
        exercise(phase.toInt().also { check(it in 0..6) },run)
    }

    private val warmups = listOf(
        "samotny strażnik", "winter garden", "夏の海", "stary most", "winter storm", "古い町",
        "zielony las", "distant mountains", "赤い花", "cichy ocean", "empty street", "夜の星"
    )

    private data class Sample(val positions: IntArray, val rust: Long, val jni: Long)

    private fun sample(ids: String, vector: FloatArray, candidate: Boolean): Sample {
        val elapsed = LongArray(1)
        val start = System.nanoTime()
        val positions = DiscoveryNative.indexMeasure(ids,vector,candidate,elapsed)
        val latency = System.nanoTime()-start
        check(elapsed[0] in 1..latency)
        return Sample(checkNotNull(positions),elapsed[0],latency)
    }

    private fun p95(times: List<Long>): Long {
        check(times.size == 300)
        return times.sorted()[284]
    }

    private fun obsolete(i: Int) = "The retired lighthouse inventory ledger number $i."

    private fun assertPruned(done: Int, docs: List<String>) {
        repeat(1000) { i ->
            val plan = passagePlan("id$i",listOf(obsolete(i),docs[i]))
            check(plan[1] < 0 && (plan[2] >= 0) == (i < done))
        }
    }

    private fun exercise(phase: Int?, runId: String = "", candidates: Boolean = false) {
        val ctx=instrumentation.targetContext
        check(ctx.packageName.endsWith(".lab"))
        if (candidates) check(ctx.packageName == "pl.jankonkol.animevault.lab" && phase == null)
        val cases=List(300,LongStories::pair)
        check(cases.size==300 && cases.flatMap { listOf(it.first,it.second) }.distinct().size==600)
        check(cases.none { (doc,q) -> doc.contains(q,true) })
        val docs=List(30000) { i -> cases.getOrNull(i)?.first ?: background(i-300) }
        check(docs.distinct().size==30000)
        val prefix = "A quiet town wakes up to another ordinary morning. ".repeat(14)
        val rows=docs.mapIndexed { i,d ->
            LibraryEntry("id$i","Story",synopsisPl=if(i<100) "$prefix\n$d" else "W mieście otwarto nową pocztę.",
                englishSynopsis=if(i>=100) "$prefix\n$d" else "The post office opened.",
                alternateTitles=when(i) {
                    in 300..1299 -> listOf(alias(i))
                    in 1300..2299 -> listOf(alias(i-1000))
                    else -> emptyList()
                },status=if(i in 1300..2299) LibraryStatus.DROPPED else LibraryStatus.WATCHING)
        }
        val before = if (phase == null) emptyList() else rows.take(1000).mapIndexed { i,row ->
            val old = "${obsolete(i)}\n$prefix"
            if (i < 100) row.copy(synopsisPl=old) else row.copy(englishSynopsis=old)
        }
        val state = ctx.noBackupFilesDir.resolve("index-recovery.state")
        val pid = Process.myPid()
        val filters=LibraryFilters(selectedStatuses=setOf(LibraryStatus.WATCHING))
        val engine=LibrarySearchEngine(rows)
        runBlocking {
            if (phase != null && phase > 0) {
                val (previousRun,previousPhase,previousPid) = state.readText().trim().split(" ")
                check(previousRun == runId && previousPhase.toInt() == phase-1 && previousPid.toInt() != pid)
                check(Granite.installed(ctx) && Granite.mini(ctx))
            }
            if (Granite.installed(ctx) && (phase == 0 || !Granite.mini(ctx))) Granite.release(ctx,true)
            if (!Granite.installed(ctx))
                Granite.install(ctx,listOf({ctx.assets.open("model_quantized.onnx")},{ctx.assets.open("tokenizer.json")}))
            try {
                check(engine.ftsReady)
                val path=ctx.noBackupFilesDir.resolve("granite-r2/tokenizer.json").path
                check(DiscoveryNative.tokens(path,prefix)!!.size==96)
                check(prefix.trim().split(" ").size > 96)
                check(DiscoveryNative.tokens(path,prefix+docs[0])!!.contentEquals(DiscoveryNative.tokens(path,prefix)!!))
                if (phase != null) check(Granite.mini(ctx))
                if (phase == 0) {
                    check(before.zip(rows).all { (old,new) -> old.id == new.id && old != new })
                    Granite.backgroundIndex(ctx,before + rows.drop(1000)) { done,_ ->
                        if (done%4096==0) report("seed indexed=$done")
                    }
                    Granite.release(ctx,false)
                    check(Granite.indexedCount(ctx,before)==1000)
                    check(Granite.indexedCount(ctx,rows.take(1000))==0)
                    state.writeText("$runId 0 $pid")
                    report("run=$runId seed=30000 changes=1000 pid=$pid")
                    return@runBlocking
                }
                if (phase != null) {
                    val done = (phase-1)*128
                    check(Granite.indexedCount(ctx,rows.take(1000))==done)
                    // Exactly one paragraph per pending entry should need encoding.
                    for (i in done until 1000) {
                        val row = rows[i]
                        val fields = listOfNotNull(row.synopsisPl,row.englishSynopsis)
                        val raw = checkNotNull(DiscoveryNative.passages(path,Json.encodeToString(fields)))
                        val texts = Json.decodeFromString<List<String>>(raw)
                        val plan = passagePlan(row.id,texts)
                        check(plan.count { it < 0 } == 1 && plan[texts.indexOf(docs[i])+1] < 0)
                    }
                    if (phase > 1) {
                        assertPruned(done,docs)
                        check(Granite.indexedCount(ctx,before)==0)
                        report("run=$runId recovered=$done stale=0 pid=$pid")
                    }
                }
                suspend fun run(q: String,times: MutableList<Long>): LibrarySearchResult {
                    val t=System.nanoTime()
                    val text=engine.hybrid(q,filters)
                    val r=Granite.fuse(ctx,q,text,rows) { engine.semanticPool(filters) }
                    times.add(System.nanoTime()-t)
                    if (phase == 6 && MatchReason.EXACT !in text.reasons.values) {
                        check(r !== text && MatchReason.SEMANTIC in r.reasons.values)
                    }
                    check(r.entries.all { it.status==LibraryStatus.WATCHING })
                    check(r.entries.distinctBy { it.id }.size==r.entries.size)
                    return r
                }
                suspend fun aliases(first: Int, count: Int): Double {
                    val times=mutableListOf<Long>()
                    repeat(count) { i ->
                        val id=i+first+300
                        val result=run(alias(id).replace("ガ","ｶﾞ"),times)
                        check(result.entries.first().id=="id$id" && result.reasons["id$id"]==MatchReason.EXACT)
                    }
                    return times.sorted()[count*95/100-1]/1e6
                }
                val start=System.nanoTime()
                val writes = Granite.backgroundIndex(ctx,rows) { done,_ ->
                    if (done%4096==0 || done==30000) report("indexed=$done ms=${(System.nanoTime()-start)/1000000}")
                    if (phase != null && phase in 1..5 && done == 128*phase) {
                        assertPruned(done,docs)
                        // The writer holds Granite's mutex. Exact hits must bypass it.
                        val ms = withTimeout(120000L) { aliases((phase-1)*200,200) }
                        check(ms <= 200)
                        state.writeText("$runId $phase $pid")
                        report("run=$runId stop=$phase committed=$done stale=0 aliases=200/200 p95Ms=$ms pid=$pid")
                        Process.killProcess(pid)
                        error("Process survived SIGKILL")
                    }
                }
                if (phase != null) {
                    check(phase == 6 && writes == 360)
                    Granite.release(ctx,false)
                    check(Granite.indexedCount(ctx,rows)==30000)
                    check(Granite.indexedCount(ctx,before)==0)
                    assertPruned(1000,docs)
                    check(Granite.backgroundIndex(ctx,rows) { _,_ -> } == 0)
                    report("run=$runId reopened=30000 changes=1000 remaining=$writes replayWrites=0 stale=0")
                }
                if (candidates) {
                    check(Granite.mini(ctx) && Granite.indexedCount(ctx,rows) == rows.size)
                    val run = java.util.UUID.randomUUID().toString()
                    val pool = engine.semanticPool(filters)
                    check(pool.size == 29000 && pool.distinctBy { it.id }.size == pool.size)
                    check(pool.all { it.status == LibraryStatus.WATCHING })
                    val ids = Json.encodeToString(pool.map { it.id })
                    var outside = 0
                    var exactAliases = 0
                    repeat(1000) { i ->
                        val id = i + 300
                        val q = alias(id).replace("ガ","ｶﾞ")
                        val text = engine.hybrid(q,filters)
                        val result = Granite.fuse(ctx,q,text,rows) { pool }
                        outside += result.entries.count { it.status != LibraryStatus.WATCHING }
                        if (result === text && result.entries.firstOrNull()?.id == "id$id" &&
                            result.reasons["id$id"] == MatchReason.EXACT) exactAliases++
                    }
                    report("run=$run library=30000 pool=29000 aliases=$exactAliases/1000 outside=$outside")
                    val languages = listOf("PL","EN","JA")
                    val overlap = IntArray(3)
                    val exact = mutableListOf<Sample>()
                    val indexed = mutableListOf<Sample>()
                    // Interleave languages. Each gets 50 pairs in each order.
                    for (n in -12 until 300) {
                        val lang = Math.floorMod(n,3)
                        val query = if (n < 0) warmups[n+12] else cases[lang*100 + n/3].second
                        val (a,b) = Granite.measureQuery(ctx,rows,query) { vector ->
                            check(vector.size == 384 && vector.all { it.isFinite() })
                            if (n % 2 == 0) sample(ids,vector,false) to sample(ids,vector,true)
                            else {
                                val first = sample(ids,vector,true)
                                sample(ids,vector,false) to first
                            }
                        }
                        for (sample in listOf(a,b)) {
                            check(sample.positions.size == 10 && sample.positions.distinct().size == 10)
                            outside += sample.positions.count { it !in pool.indices || pool[it].status != LibraryStatus.WATCHING }
                        }
                        if (n < 0) continue
                        exact.add(a)
                        indexed.add(b)
                        val hits = b.positions.count { it in a.positions }
                        overlap[lang] += hits
                        report("run=$run pair=$n lang=${languages[lang]} first=${if (n%2 == 0) "exact" else "candidate"} " +
                            "hits=$hits rustNs=${a.rust},${b.rust} jniNs=${a.jni},${b.jni}")
                    }
                    val rustA = p95(exact.map { it.rust })
                    val rustB = p95(indexed.map { it.rust })
                    val jniA = p95(exact.map { it.jni })
                    val jniB = p95(indexed.map { it.jni })
                    val passed = overlap.sum() >= 2970 && rustB*5 <= rustA*4 && jniB*5 <= jniA*4 &&
                        exactAliases == 1000 && outside == 0
                    report("run=$run hits=${overlap.sum()}/3000 byLang=${overlap.joinToString(",")} " +
                        "rustP95Ns=$rustA,$rustB jniP95Ns=$jniA,$jniB aliases=$exactAliases/1000 outside=$outside " +
                        "decision=${if (passed) "ELIGIBLE" else "KEEP_EXACT"}")
                    return@runBlocking
                }
                repeat(6) { run("a distant world",mutableListOf()) }
                val exactTime=aliases(0,1000)
                report("aliases=1000/1000 p95Ms=$exactTime")
                var passed=exactTime<=200
                for ((k,lang) in listOf("PL","EN","JA").withIndex()) {
                    val times=mutableListOf<Long>()
                    val hits=(k*100 until (k+1)*100).count { i ->
                        val result=run(cases[i].second,times)
                        result.entries.take(10).any { it.id=="id$i" }
                    }
                    val ms=times.sorted()[94]/1e6
                    report("lang=$lang recall=$hits/100 p95Ms=$ms outside=0")
                    if (ms>200 || hits<90) passed=false
                }
                check(passed)
                Granite.release(ctx,false)
                check(Granite.indexedCount(ctx,rows.take(300))==300)
                check(Granite.indexedCount(ctx,listOf(rows.first().copy(synopsisPl=prefix+"\nNowe zakończenie")))==0)
                report("reopened=300 stale=0")
                if (phase == 6) {
                    check(state.delete())
                    report("run=$runId quality=PASS")
                }
            } finally { Granite.release(ctx,false); engine.close() }
        }
    }
}
