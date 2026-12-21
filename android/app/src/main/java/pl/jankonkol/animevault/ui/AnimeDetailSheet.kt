package pl.jankonkol.animevault.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import pl.jankonkol.animevault.R
import pl.jankonkol.animevault.data.animeDNA
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryStatus
import pl.jankonkol.animevault.data.RelatedSeason
import pl.jankonkol.animevault.data.TagGlossary
import pl.jankonkol.animevault.data.canIncrement
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.isAutomatic
import pl.jankonkol.animevault.data.knownEpisodeTotal
import pl.jankonkol.animevault.data.rankedTags
import pl.jankonkol.animevault.data.romanceKind
import pl.jankonkol.animevault.data.posterUrl

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AnimeDetailScreen(
    entry: LibraryEntry,
    editableStatus: LibraryStatus?,
    approveTag: suspend (pl.jankonkol.animevault.data.SuggestedTag) -> Unit,
    libraryEntries: List<LibraryEntry>,
    onRelatedSeason: (LibraryEntry) -> Unit,
    onScore: (Int) -> Unit,
    onEpisodeChange: (Int) -> Unit,
    onStatus: (LibraryStatus) -> Unit,
    onComments: (String) -> Unit,
) {
    val title = entry.displayTitle(LocalTitleLanguage.current)
    val context = LocalContext.current
    val listState = key(entry.id) { rememberLazyListState() }
    val relatedSeasons = remember(entry.id, entry.malId, entry.relatedSeasons, libraryEntries) {
        entry.relatedSeasons
            .map { it.copy(title = it.title.trim()) }
            .filter { it.title.isNotEmpty() }
            .distinct()
            .map { it to it.libraryMatch(libraryEntries, entry.id) }
    }
    var noteDraft by rememberSaveable(entry.id, entry.malId) { mutableStateOf<String?>(null) }
    var glossaryTarget by remember(entry.id) { mutableStateOf<String?>(null) }
    var copyFeedback by remember(entry.id, title) { mutableIntStateOf(0) }
    val copied = copyFeedback > 0
    LaunchedEffect(copyFeedback) {
        if (copied) {
            delay(1800)
            copyFeedback = 0
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Top),
        horizontalAlignment = Alignment.Start,
    ) {
        item(key = "header") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Cover(entry.coverUrl, Modifier.width(110.dp).height(155.dp), fit = true, malId = entry.malId)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.headlineSmall)
                        IconButton(
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("Tytuł anime", title))
                                copyFeedback++
                            },
                            modifier = Modifier.semantics {
                                if (copied) stateDescription = "Skopiowano tytuł"
                            },
                        ) {
                            if (copied) {
                                Icon(Icons.Default.Check, contentDescription = "Kopiuj tytuł", Modifier.size(20.dp), tint = VaultGreen)
                            } else {
                                Icon(painterResource(R.drawable.ic_copy), contentDescription = "Kopiuj tytuł", Modifier.size(20.dp), tint = VaultAccent)
                            }
                        }
                    }
                    val metadata = listOfNotNull(
                        entry.year?.toString(),
                        entry.knownEpisodeTotal?.let { "$it odc." },
                    )
                    if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "))
                    StatusPill(editableStatus ?: entry.status)
                    TrailerButton(entry.trailerUrl)
                }
            }
        }
        item(key = "watch-action") {
            OgladajAnimeButton(entry.romajiTitle?.takeIf(String::isNotBlank) ?: entry.title, entry.watchPageURL)
        }
        item(key = "your-library") {
            VaultCard(padding = PaddingValues(14.dp), spacing = 14.dp) {
                Text("Twoja biblioteka", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                DetailSection("Twoja ocena") {
                    RatingSelector(entry.score, onScore, stars = true)
                    if (entry.score != null) TextButton(onClick = { onScore(0) }) { Text("Usuń ocenę") }
                }
                DetailSection("Postęp") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        FilledTonalButton(
                            onClick = { onEpisodeChange(-1) },
                            enabled = entry.episodesWatched > 0,
                            modifier = Modifier.semantics { contentDescription = "Odejmij odcinek" },
                        ) { Text("−") }
                        Text(entry.progress, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
                        FilledTonalButton(
                            onClick = { onEpisodeChange(1) },
                            enabled = entry.canIncrement,
                            modifier = Modifier.semantics { contentDescription = "Dodaj odcinek" },
                        ) { Text("+1") }
                    }
                }
                DetailSection("Status") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (status in LibraryStatus.entries) {
                            if (status == LibraryStatus.PLANNED || status == LibraryStatus.UPCOMING) continue
                            val automatic = status == LibraryStatus.INTERESTED
                            val label = when {
                                !automatic -> status.label
                                entry.status.isAutomatic -> entry.status.label
                                else -> "Automatyczny"
                            }
                            FilterChip(
                                selected = if (automatic) editableStatus?.isAutomatic == true else status == editableStatus,
                                onClick = { onStatus(status) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                DetailSection("Notatka") {
                    val draft = noteDraft
                    if (draft == null) {
                        entry.notes?.takeIf(String::isNotBlank)?.let { DetailBody(it) }
                        TextButton(onClick = { noteDraft = entry.notes.orEmpty() }) {
                            Text(if (entry.notes.isNullOrBlank()) "Dodaj notatkę" else "Edytuj notatkę")
                        }
                    } else {
                        OutlinedTextField(
                            value = draft, onValueChange = { noteDraft = it },
                            label = { Text("Notatka") },
                            modifier = Modifier.fillMaxWidth(), minLines = 2,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                onComments(draft)
                                noteDraft = null
                            }, enabled = draft != entry.notes.orEmpty()) { Text("Zapisz") }
                            TextButton(onClick = { noteDraft = null }) { Text("Anuluj") }
                        }
                    }
                }
            }
        }
        if (relatedSeasons.isNotEmpty()) {
            item(key = "related-seasons") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Powiązane sezony", Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    for ((season, libraryEntry) in relatedSeasons) {
                        RelatedSeasonCard(season, libraryEntry, onRelatedSeason)
                    }
                }
            }
        }
        if (editableStatus != null) item(key = "tag-" + entry.id) { TagSuggestion(entry,approveTag) }
        item(key = "anime-information") { AnimeInformation(entry) { glossaryTarget = it } }
    }
    glossaryTarget?.let { label ->
        AlertDialog(
            onDismissRequest = { glossaryTarget = null },
            title = { Text(label) },
            text = { Text(TagGlossary.lookup(label) ?: "Brak polskiej definicji w słowniku AnimeVault.") },
            confirmButton = {
                TextButton(onClick = { glossaryTarget = null }) { Text("Zamknij") }
            },
        )
    }
}

@Composable
private fun OgladajAnimeButton(title: String, watchPageURL: String?) {
    val context = LocalContext.current
    val uri = remember(title, watchPageURL) {
        val direct = watchPageURL?.let(Uri::parse)?.takeIf {
            it.scheme == "https" && it.host.equals("ogladajanime.pl", ignoreCase = true) &&
                it.port in listOf(-1, 443) && it.userInfo == null &&
                it.path?.let { path -> path.startsWith("/anime/") && path.length > "/anime/".length } == true
        }
        if (direct != null) return@remember direct.buildUpon().clearQuery().fragment(null).build()
        val query = title.replace(Regex("[\\[\\]]"), "").replace(Regex("[(){}]"), " ")
            .trim().replace(Regex("\\s+"), " ").take(80)
        Uri.Builder().scheme("https").authority("ogladajanime.pl")
            .appendPath("search").appendPath("name").appendPath(query).build()
    }
    var unavailable by remember(uri) { mutableStateOf(false) }
    Column {
        FilledTonalButton(
            onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: ActivityNotFoundException) {
                    unavailable = true
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
            Text("Zobacz w OglądajAnime", Modifier.padding(start = 8.dp))
        }
        if (unavailable) DetailBody("Brak aplikacji do otwarcia linku.")
    }
}

@Composable
private fun RelatedSeasonCard(
    season: RelatedSeason,
    libraryEntry: LibraryEntry?,
    onOpen: (LibraryEntry) -> Unit,
) {
    val metadata = listOfNotNull(
        (season.year ?: libraryEntry?.year)?.takeIf { it > 0 }?.toString(),
        (season.episodes ?: libraryEntry?.knownEpisodeTotal)?.takeIf { it > 0 }?.let { "$it odc." },
    ).joinToString(" · ")
    val label = season.relationLabel?.trim()
    val badge = when {
        label.equals("Poprzedni sezon", ignoreCase = true) -> "← Poprzedni sezon"
        label.equals("Następny sezon", ignoreCase = true) -> "Następny sezon →"
        else -> label.orEmpty()
    }
    VaultCard(
        onClick = libraryEntry?.let { { onOpen(it) } },
        containerColor = VaultElevated,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(posterUrl(season.coverUrl) ?: posterUrl(libraryEntry?.coverUrl), Modifier.width(46.dp).height(64.dp), malId = season.malId ?: libraryEntry?.malId)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (badge.isNotEmpty()) VaultPill(badge, VaultAccent, VaultSurface)
                Text(season.title, style = MaterialTheme.typography.titleSmall)
                if (metadata.isNotEmpty()) {
                    Text(
                        metadata, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (libraryEntry != null) {
                    StatusPill(libraryEntry.status)
                } else {
                    VaultPill("Poza biblioteką", MaterialTheme.colorScheme.onSurfaceVariant, VaultSurface)
                }
            }
            if (libraryEntry != null) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = VaultAccent)
            }
        }
    }
}

@Composable
private fun EnglishSynopsis(entryId: String, summary: String) {
    var expanded by rememberSaveable(entryId) { mutableStateOf(false) }
    val expansionDescription = if (expanded) "Rozwinięte" else "Zwinięte"
    VaultCard(padding = PaddingValues(0.dp)) {
        Surface(
            onClick = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth().semantics { stateDescription = expansionDescription },
            color = VaultElevated,
        ) {
            Row(
                Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Opis po angielsku", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                )
            }
        }
        if (expanded) {
            DetailBody(
                summary,
                Modifier.fillMaxWidth().padding(12.dp),
            )
        }
    }
}

@Composable
private fun AnimeInformation(entry: LibraryEntry, onExplain: (String) -> Unit) {
    val facts = listOf("Studio" to entry.studio, "Kraj" to entry.country, "Reżyser" to entry.director)
        .mapNotNull { (label, value) -> value?.takeIf(String::isNotBlank)?.let { label to it } }
    val cast = entry.cast.filter(String::isNotBlank)
    val openings = entry.openingThemes.filter(String::isNotBlank)
    val endings = entry.endingThemes.filter(String::isNotBlank)
    val warnings = entry.contentWarnings.filter(String::isNotBlank)
    val platforms = entry.streamingPlatforms.map(String::trim).filter(String::isNotEmpty).distinct()
    val summary = entry.aiSummary?.takeIf(String::isNotBlank)
    val profile = remember(entry.id, entry.malId, entry.dna, entry.dnaProfile) { entry.animeDNA }
    val dimensions = remember(profile) { profile?.scores().orEmpty() }
    val categories = remember(profile) { profile?.categories().orEmpty() }
    val tags = remember(entry.id, entry.malId, entry.tags) { entry.tags.rankedTags() }
    val music = listOf("OP" to openings, "ED" to endings).filter { (_, tracks) -> tracks.isNotEmpty() }
    val genres = remember(entry.id, entry.malId, entry.genres, entry.subgenres) {
        (entry.genres + entry.subgenres).map(String::trim).filter(String::isNotEmpty).distinct()
    }
    val romance = entry.romanceKind
    val romanceSummary = entry.romanceDynamicSummaryPL?.takeIf(String::isNotBlank)
    val polishSynopsis = entry.synopsisPl?.takeIf(String::isNotBlank)
    val englishSynopsis = remember(entry.id, entry.malId, entry.englishSynopsis, entry.wikipediaEnSummary) {
        listOfNotNull(entry.englishSynopsis, entry.wikipediaEnSummary)
            .filter(String::isNotBlank).distinct().joinToString("\n\n").takeIf(String::isNotEmpty)
    }
    val hasAdditionalInformation = summary != null || facts.isNotEmpty() || cast.isNotEmpty() ||
        music.isNotEmpty() || platforms.isNotEmpty() || warnings.isNotEmpty()
    if (tags.isEmpty() && genres.isEmpty() && dimensions.isEmpty() && categories.isEmpty() &&
        romance == null && romanceSummary == null && polishSynopsis == null && englishSynopsis == null && !hasAdditionalInformation
    ) return

    VaultCard(padding = PaddingValues(14.dp), spacing = 14.dp) {
        Text("Informacje o anime", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (tags.isNotEmpty()) {
            DetailSection("Tagi") {
                DetailPills(tags.map { "${it.name} · ${it.rank}%" to it.name }, onExplain)
            }
        }
        if (genres.isNotEmpty()) {
            DetailSection("Gatunki i podgatunki") { DetailPills(genres.map { it to it }, onExplain) }
        }
        if (dimensions.isNotEmpty() || categories.isNotEmpty()) {
            DetailSection("Profil DNA (10 wymiarów)") {
                if (categories.isNotEmpty()) DetailPills(categories.map { it to it }, onExplain)
                for ((label, score) in dimensions) {
                    Column(
                        Modifier.glossaryClick(label, onExplain),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text("$score/3", style = MaterialTheme.typography.labelSmall)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            repeat(3) { step ->
                                Box(
                                    Modifier.weight(1f).height(4.dp)
                                        .background(if (step < score) VaultAccent else VaultStroke, CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (romance != null || romanceSummary != null) {
            DetailSection("Dynamika romansu") {
                if (romance != null) {
                    DetailPills(listOf(romance.label to romance.label), onExplain)
                }
                (romanceSummary ?: romance?.label?.let(TagGlossary::lookup))?.let { DetailBody(it) }
            }
        }
        if (polishSynopsis != null) {
            DetailSection("Opis po polsku") { DetailBody(polishSynopsis) }
        }
        englishSynopsis?.let { EnglishSynopsis(entry.id, it) }
        if (hasAdditionalInformation) {
            Text("Reszta informacji", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (summary != null) {
                DetailSection("Podsumowanie AI") { DetailBody(summary) }
            }
            if (facts.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((label, value) in facts) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(label, style = MaterialTheme.typography.labelMedium)
                            DetailBody(value)
                        }
                    }
                }
            }
            if (cast.isNotEmpty()) {
                DetailSection("Obsada") { DetailBody(cast.joinToString(" · ")) }
            }
            if (music.isNotEmpty()) {
                DetailSection("Muzyka OP / ED") {
                    for ((label, tracks) in music) {
                        Text(label, style = MaterialTheme.typography.labelMedium)
                        tracks.forEach { DetailBody(it) }
                    }
                }
            }
            if (platforms.isNotEmpty()) {
                DetailSection("Gdzie obejrzeć") { DetailBody(platforms.joinToString(" · ")) }
            }
            if (warnings.isNotEmpty()) {
                DetailSection("Ostrzeżenia o treści") { DetailBody(warnings.joinToString(" · ")) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailPills(labels: List<Pair<String, String>>, onExplain: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for ((label, glossaryKey) in labels) {
            VaultPill(label, MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.glossaryClick(glossaryKey, onExplain))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.glossaryClick(label: String, onExplain: (String) -> Unit): Modifier = combinedClickable(
    onClick = { onExplain(label) },
    onLongClick = { onExplain(label) },
    onLongClickLabel = "Wyjaśnij: $label",
)

@Composable
private fun DetailSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
private fun DetailBody(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
