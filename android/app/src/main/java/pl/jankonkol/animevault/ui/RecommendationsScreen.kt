package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.jankonkol.animevault.data.FeedbackReason
import pl.jankonkol.animevault.data.FeedbackSentiment
import pl.jankonkol.animevault.data.FeedbackSignal
import pl.jankonkol.animevault.data.HubBundlePayload
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.Recommendation
import pl.jankonkol.animevault.data.RecommendationMode
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.RecommendationPages
import pl.jankonkol.animevault.data.backlogPages

@Composable
private fun rememberRankingState(ranking: Any) = RankingState(
    rememberSaveable(ranking) { mutableStateOf(0) },
    rememberSaveable(ranking) { mutableStateOf(false) },
    remember(ranking) { mutableStateOf<String?>(null) },
)

private class RankingState(
    pageState: androidx.compose.runtime.MutableState<Int>,
    exhaustedState: androidx.compose.runtime.MutableState<Boolean>,
    warningState: androidx.compose.runtime.MutableState<String?>,
) {
    var page by pageState
    var exhausted by exhaustedState
    var warning by warningState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecommendationsScreen(
    bundle: HubBundlePayload,
    onRefresh: suspend () -> String?,
    onOpen: (Recommendation) -> Unit,
    onOpenBacklog: (LibraryEntry) -> Unit,
    onUpcoming: (Recommendation) -> Unit,
    onOpinion: (Recommendation, FeedbackSentiment?, FeedbackReason?) -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(RecommendationMode.NEW_ANIME) }
    var reasonTarget by remember { mutableStateOf<Recommendation?>(null) }
    val newState = rememberRankingState(bundle.recommendations.map { it.id })
    val backlogState = rememberRankingState(bundle.backlogRecommendations to bundle.backlogReserve)
    val state = if (mode == RecommendationMode.BACKLOG) backlogState else newState
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val feedback = remember(bundle.feedbackSignals) {
        bundle.feedbackSignals.filterNot { it.deleted }.associateBy(FeedbackSignal::identity)
    }
    val newPages = remember(bundle.recommendations, bundle.libraryEntries) { RecommendationPages(bundle) }
    val backlogPages = remember(bundle) { bundle.backlogPages() }
    val pages = if (mode == RecommendationMode.BACKLOG) backlogPages else newPages
    val currentPage = pages.visiblePage(state.page)
    val (weights, preferences) = rememberPreferences(bundle.recommendations)
    val recommendations = remember(newPages, currentPage, weights) {
        personalize(newPages.items(currentPage), weights)
    }
    val backlog = backlogPages.items(currentPage)

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
            VaultSegments(RecommendationMode.entries, mode, { mode = it }, RecommendationMode::label)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (mode == RecommendationMode.NEW_ANIME) preferences()
            TextButton(
                enabled = !refreshing,
                onClick = {
                    refreshing = true
                    state.warning = null
                    val next = pages.next(currentPage)
                    if (next != null) state.page = next
                    state.exhausted = next == null
                    scope.launch {
                        try {
                            state.warning = onRefresh()
                        } finally {
                            refreshing = false
                        }
                    }
                },
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Text("Reset")
            }
            }
            state.warning?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (state.exhausted && pages.next(currentPage) == null) {
                Text("Brak kolejnych zapisanych rekomendacji.")
            }
        }
        key(mode, currentPage) {
            VaultList(spacing = 14.dp, modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (mode == RecommendationMode.BACKLOG) {
                    if (backlog.isEmpty()) {
                        item { EmptyNotice("Brak nieobejrzanych anime", "Dodaj tytuły do biblioteki, aby wrócić do nich później.") }
                    }
                    items(backlog, key = LibraryEntry::id, contentType = { "backlog" }) { entry ->
                        VaultCard(onClick = { onOpenBacklog(entry) }) { EntrySummary(entry) }
                    }
                } else {
                    if (recommendations.isEmpty()) {
                        item { EmptyNotice("Brak nowych rekomendacji", "Sprawdź połączenie z Mac mini w Ustawieniach.") }
                    }
                    items(recommendations, key = { it.item.id }, contentType = { "recommendation" }) { pick ->
                        val recommendation = pick.item
                        val identity = FeedbackSignal(recommendation.malId, recommendation.title, FeedbackSentiment.LIKE).identity()
                        RecommendationCard(
                            recommendation, explanation = pick.explanation,
                            title = recommendation.displayTitle(LocalTitleLanguage.current),
                            opinion = feedback[identity],
                            onOpen = { onOpen(recommendation) },
                            onUpcoming = { onUpcoming(recommendation) },
                            onLike = { onOpinion(recommendation, FeedbackSentiment.LIKE, null) },
                            onDislike = { reasonTarget = recommendation },
                            onUndo = { onOpinion(recommendation, null, null) },
                        )
                    }
                }
            }
        }
    }

    reasonTarget?.let { recommendation ->
        ModalBottomSheet(
            onDismissRequest = { reasonTarget = null },
            containerColor = VaultSidebar,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item { Text("Co Cię zniechęciło?", style = MaterialTheme.typography.headlineSmall) }
                items(FeedbackReason.entries, key = { it.name }, contentType = { "reason" }) { reason ->
                    TextButton(
                        onClick = {
                            onOpinion(recommendation, FeedbackSentiment.DISLIKE, reason)
                            reasonTarget = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopStart) { Text(reason.label) }
                    }
                }
            }
        }
    }
}

private val FeedbackReason.label: String
    get() = when (this) {
        FeedbackReason.HAREM_OR_TRIANGLE -> "Harem / trójkąt"
        FeedbackReason.GENERIC_ISEKAI -> "Schematyczne isekai"
        FeedbackReason.CHILDISH_HUMOR -> "Dziecinny humor"
        FeedbackReason.SEXUALIZED_HUMOR -> "Ecchi"
        FeedbackReason.VISUAL_STYLE -> "Kreska"
        FeedbackReason.NOT_MY_TASTE -> "Zły klimat"
        FeedbackReason.AUDIO_LANGUAGE -> "Język lub dubbing"
        FeedbackReason.ALREADY_SEEN -> "Już oglądałem"
        FeedbackReason.WRONG_SEASON -> "Zły sezon lub kolejność"
        FeedbackReason.UNWANTED_FORMAT -> "Nieodpowiedni format"
        FeedbackReason.UNAVAILABLE -> "Brak dostępności"
        FeedbackReason.NOT_NOW -> "Może później"
        FeedbackReason.OTHER -> "Inny powód"
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendationCard(
    item: Recommendation,
    explanation: String,
    title: String,
    opinion: FeedbackSignal?,
    onOpen: () -> Unit,
    onUpcoming: () -> Unit,
    onLike: () -> Unit,
    onDislike: () -> Unit,
    onUndo: () -> Unit,
) {
    VaultCard(onClick = onOpen, padding = PaddingValues(12.dp), spacing = 8.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(item.coverUrl, Modifier.width(72.dp).height(102.dp), malId = item.malId)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                VaultPill("${item.matchPercent}% dopasowania", MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
                Text(title, style = MaterialTheme.typography.titleLarge)
                item.score?.takeIf { it.isFinite() && it > 0 }?.let {
                    val formatted = String.format(java.util.Locale.forLanguageTag("pl"), "%.2f", it)
                    Text("Ocena katalogowa · $formatted", style = MaterialTheme.typography.labelMedium)
                }
                TrailerButton(item.trailerUrl)
            }
        }
        if (explanation.isNotEmpty()) Text(explanation, color = MaterialTheme.colorScheme.primary)
        item.reason?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        item.summaryPl?.takeIf(String::isNotBlank)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(onClick = onUpcoming) {
                Text("+ Do biblioteki")
            }
            FilledTonalButton(
                onClick = onLike,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (opinion?.sentiment == FeedbackSentiment.LIKE) VaultGreen.copy(alpha = 0.18f) else VaultElevated,
                    contentColor = VaultGreen,
                ),
            ) { Text("👍 Trafia") }
            FilledTonalButton(
                onClick = onDislike,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (opinion?.sentiment == FeedbackSentiment.DISLIKE) VaultRed.copy(alpha = 0.18f) else VaultElevated,
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) { Text("👎 Nie trafia") }
            if (opinion?.sentiment != null) TextButton(onClick = onUndo) { Text("Cofnij opinię") }
        }
        if (opinion?.sentiment == FeedbackSentiment.DISLIKE) {
            opinion.reason?.let { Text(it.label, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium) }
        }
    }
}
