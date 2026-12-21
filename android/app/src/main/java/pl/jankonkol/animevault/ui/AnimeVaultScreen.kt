package pl.jankonkol.animevault.ui

import pl.jankonkol.animevault.Event
import pl.jankonkol.animevault.Telemetry
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import pl.jankonkol.animevault.R
import pl.jankonkol.animevault.VaultServices
import pl.jankonkol.animevault.data.DEFAULT_RATING_SORT
import pl.jankonkol.animevault.data.LibraryEntry
import pl.jankonkol.animevault.data.LibraryFilters
import pl.jankonkol.animevault.data.LibraryLookup
import pl.jankonkol.animevault.data.LibrarySearchSnapshot
import pl.jankonkol.animevault.data.LibrarySearchResult
import pl.jankonkol.animevault.data.posterUrl
import pl.jankonkol.animevault.data.LocalVaultRepository
import pl.jankonkol.animevault.data.TitleLanguage
import pl.jankonkol.animevault.data.UNRATED_SCORE
import pl.jankonkol.animevault.data.displayTitle
import pl.jankonkol.animevault.data.RatingSort
import pl.jankonkol.animevault.data.ratingEntries
import pl.jankonkol.animevault.data.ratingFilterCounts
import pl.jankonkol.animevault.data.resolveForOpen
import pl.jankonkol.animevault.data.withReleaseStatus
import pl.jankonkol.animevault.data.withReleaseStatuses
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

internal enum class VaultTab(val label: String) {
    LIBRARY("Biblioteka"),
    RATINGS("Oceny"),
    FOR_YOU("Dla Ciebie"),
    CALENDAR("Kalendarz"),
    SEASONS("Sezony"),
}

@Composable
private fun VaultTabIcon(tab: VaultTab) {
    val icon = when (tab) {
        VaultTab.LIBRARY -> Icons.AutoMirrored.Filled.List
        VaultTab.RATINGS -> Icons.Default.Star
        VaultTab.FOR_YOU -> Icons.Default.FavoriteBorder
        VaultTab.CALENDAR -> Icons.Default.DateRange
        VaultTab.SEASONS -> null
    }
    if (icon == null) Icon(painterResource(R.drawable.ic_seasons), contentDescription = null)
    else Icon(icon, contentDescription = null)
}

@Composable
internal fun AnimeVaultScreen(services: VaultServices) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE) }
    val profile by services.repository.views.collectAsStateWithLifecycle()
    val key = languageKey(profile.importedLanguage)
    var language by remember(key,profile.importedLanguage) {
        val saved = preferences.getString(key, profile.importedLanguage)
        mutableStateOf(TitleLanguage.entries.find { it.name == saved } ?: TitleLanguage.ENGLISH)
    }
    CompositionLocalProvider(LocalTitleLanguage provides language, LocalImportedWeights provides profile.importedWeights) {
        VaultContent(services) { selected ->
            language = selected
            preferences.edit().putString(key, selected.name).apply()
        }
    }
}

@Composable
private fun VaultContent(services: VaultServices, onTitleLanguage: (TitleLanguage) -> Unit) {
    val state by services.repository.views.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(pageCount = { VaultTab.entries.size })
    val pages = rememberSaveableStateHolder()
    val activeTab = VaultTab.entries[pagerState.currentPage]
    LaunchedEffect(pagerState.settledPage) {
        when (VaultTab.entries[pagerState.settledPage]) {
            VaultTab.CALENDAR -> Telemetry.hit(Event.CALENDAR)
            VaultTab.FOR_YOU -> Telemetry.hit(Event.RECOMMENDATIONS)
            else -> Unit
        }
    }
    val query = rememberSaveable { mutableStateOf("") }
    var libraryReset by rememberSaveable { mutableIntStateOf(0) }
    var libraryFilters by rememberSaveable(stateSaver = LibraryFiltersSaver) { mutableStateOf(LibraryFilters()) }
    var scoreFilter by rememberSaveable { mutableStateOf<Int?>(UNRATED_SCORE) }
    var ratingSort by rememberSaveable { mutableStateOf(DEFAULT_RATING_SORT) }
    var detail by remember { mutableStateOf<LibraryEntry?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var catalogOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsVisited by remember { mutableStateOf(settingsOpen) }
    BackHandler(enabled = settingsOpen || detail != null) {
        if (settingsOpen) settingsOpen = false else detail = null
    }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var zone by remember { mutableStateOf(ZoneId.systemDefault()) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var releaseClock by remember { mutableStateOf(java.time.Instant.now()) }
    val bundle = remember(state.bundle, releaseClock) {
        state.bundle.withReleaseStatuses(releaseClock, display = true)
    }
    val entries = bundle.libraryEntries
    val librarySearch = remember(entries) { LibrarySearchSnapshot(entries) }
    var hybrid by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(librarySearch) {
        onDispose {
            librarySearch.retire()
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { librarySearch.close() }
        }
    }
    val language = LocalTitleLanguage.current
    val search = LibraryLookup(librarySearch, query.value, language, hybrid)
    val needsSearch = search.query.isNotBlank() || libraryFilters.activeCount > 0
    // The verified cached rows are immediately usable. Indexing and facet counts
    // are needed only after a search or when the filter sheet is opened.
    val library = if (needsSearch) currentSearchResult(search, libraryFilters) else remember(entries, language) {
        val recent = ratingEntries(entries, null, RatingSort.UPDATED) { it.displayTitle(language) }
        LibrarySearchResult(recent, emptyMap(), entries.size, emptyMap(), entries.size, emptyMap(), emptyList())
    }
    // Defer secondary pages' data preparation until their content or header needs it.
    val scoreCounts by remember(bundle.libraryEntries) {
        lazy(LazyThreadSafetyMode.NONE) { ratingFilterCounts(bundle.libraryEntries) }
    }
    val ratings by remember(bundle.libraryEntries, scoreFilter, ratingSort, language) {
        lazy(LazyThreadSafetyMode.NONE) { ratingEntries(bundle.libraryEntries, scoreFilter, ratingSort) { it.displayTitle(language) } }
    }
    val weeks by remember(bundle.airingSchedule, bundle.libraryEntries, today, zone, releaseClock) {
        lazy(LazyThreadSafetyMode.NONE) { CalendarWeek.entries.associateWith { calendarDays(bundle, today, zone, it, releaseClock) } }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(services, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withFrameNanos { }
            try {
                services.autoSync(pull = true, foreground = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed silent pull leaves the verified offline library available.
            }
        }
    }
    LaunchedEffect(services) {
        withFrameNanos { }
        withContext(Dispatchers.IO) { services.repository.loadCachedKnowledge() }
        if (services.repository.views.value.pendingDeltaCount > 0) services.scheduleOutbox()
    }
    LaunchedEffect(services) {
        while (true) {
            zone = ZoneId.systemDefault()
            releaseClock = java.time.Instant.now()
            today = releaseClock.atZone(zone).toLocalDate()
            withContext(Dispatchers.Default) { services.repository.refreshReleaseStatuses() }
            delay(60_000L)
        }
    }

    fun edit(action: (LocalVaultRepository.EditStamp) -> Boolean) {
        val stamp = services.repository.editStamp()
        scope.launch {
            try {
                services.edit { action(stamp) }
            } catch (_: IOException) {
                snackbar.showSnackbar("Nie udało się zapisać zmiany.")
            }
        }
    }

    ReportDrawnWhen { activeTab != VaultTab.LIBRARY || library != null }
    val count = when (activeTab) {
        VaultTab.LIBRARY -> library?.entries?.size?.toString()
        VaultTab.RATINGS -> ratings.size.toString()
        VaultTab.FOR_YOU, VaultTab.CALENDAR, VaultTab.SEASONS -> null
    }
    if (catalogOpen) {
        CatalogSearchSheet(query.value, entries, onAdd = { selection ->
            var added = 0
            services.edit {
                added = services.repository.addCatalogEntries(selection)
                added > 0
            }
            if (added > 0) {
                libraryReset++
                scope.launch { snackbar.showSnackbar("Dodano do biblioteki: $added") }
            }
            added > 0
        }, onDismiss = { catalogOpen = false })
    }
    Scaffold(
        topBar = {
            VaultHeader(
                title = when {
                    settingsOpen -> "Ustawienia"
                    detail != null -> "Szczegóły anime"
                    else -> activeTab.label
                },
                count = count.takeUnless { settingsOpen || detail != null },
                pendingSync = state.pendingDeltaCount > 0,
                settingsOpen = settingsOpen,
                onCatalog = if (activeTab == VaultTab.LIBRARY) ({ catalogOpen = true }) else null,
                onSettings = {
                    settingsOpen = true
                    settingsVisited = true
                },
                onCloseSettings = { settingsOpen = false },
                onCloseDetail = if (detail != null) ({ detail = null }) else null,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                HorizontalDivider(color = VaultStroke)
                NavigationBar(containerColor = VaultSidebar, tonalElevation = 0.dp) {
                    VaultTab.entries.forEach { destination ->
                        NavigationBarItem(
                            selected = !settingsOpen && activeTab == destination,
                            onClick = {
                                detail = null
                                settingsOpen = false
                                if (destination == VaultTab.LIBRARY) {
                                    query.value = ""
                                    libraryFilters = LibraryFilters()
                                    libraryReset++
                                }
                                scope.launch { pagerState.animateScrollToPage(destination.ordinal) }
                            },
                            icon = { VaultTabIcon(destination) },
                            label = {
                                Text(
                                    destination.label, style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopStart,
        ) {
            if (!settingsOpen && detail == null) HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.Top,
                key = { VaultTab.entries[it].name },
            ) { index ->
                val tab = VaultTab.entries[index]
                pages.SaveableStateProvider(tab.name) {
                    when (tab) {
                        VaultTab.LIBRARY -> key(libraryReset) {
                            LibraryScreen(
                                allRows = entries,
                                hybrid = hybrid, onHybrid = { hybrid=it },
                                resolvedQuery = search.query,
                                result = library, emptyLibrary = bundle.libraryEntries.isEmpty(),
                                query = query,
                                filters = libraryFilters,
                                onFilters = { libraryFilters = it },
                                search = search,
                                onOpen = { detail = it },
                            )
                        }
                        VaultTab.RATINGS -> RatingsScreen(
                            entries = ratings, filter = scoreFilter, onFilter = {
                                Telemetry.hit(Event.FILTER)
                                scoreFilter = it
                            },
                            totalCount = bundle.libraryEntries.size, scoreCounts = scoreCounts,
                            sort = ratingSort, onSort = { ratingSort = it },
                            onScore = { id, score -> edit { services.repository.setScore(id, score, it) } },
                            onOpen = { detail = it },
                        )
                        VaultTab.FOR_YOU -> RecommendationsScreen(
                            bundle,
                            onRefresh = {
                                val warning = try {
                                    val result = services.refreshRanking()
                                    when {
                                        result == null -> "Sparuj urządzenie z Mac mini w Ustawieniach."
                                        result.status == 404 -> "Mac mini nie udostępnia jeszcze migawki."
                                        else -> null
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    syncError(error)
                                }
                                warning
                            },
                            onOpen = { item -> detail = item.asLibraryEntry(item.id).withReleaseStatus(java.time.Instant.now()) },
                            onOpenBacklog = { detail = it },
                            onUpcoming = { item -> edit { services.repository.addUpcoming(item, it) } },
                            onOpinion = { item, sentiment, reason ->
                                edit { services.repository.recordOpinion(item, sentiment, reason, it) }
                            },
                        )
                        VaultTab.CALENDAR -> CalendarScreen(weeks, today) { detail = it }
                        VaultTab.SEASONS -> SeasonsScreen(
                            bundle, today, onOpen = { detail = it },
                            onAdd = { item -> edit { services.repository.addCatalogEntry(item, it) } },
                        )
                    }
                }
            }
            detail?.takeUnless { settingsOpen }?.let { anime ->
                val entry = remember(bundle, anime) { bundle.resolveForOpen(anime) }
                val standalone = if (entry == null) remember(anime, state.knowledgeSequence) {
                    services.repository.enrichDetails(anime)
                } else null
                AnimeDetailScreen(
                    entry = entry?.copy(
                        coverUrl = posterUrl(entry.coverUrl) ?: posterUrl(anime.coverUrl), synopsisPl = entry.synopsisPl ?: anime.synopsisPl,
                        trailerUrl = entry.trailerUrl ?: anime.trailerUrl, year = entry.year ?: anime.year,
                        genres = entry.genres.ifEmpty { anime.genres },
                        englishTitle = entry.englishTitle ?: anime.englishTitle,
                        romajiTitle = entry.romajiTitle ?: anime.romajiTitle,
                    ) ?: standalone ?: anime,
                    editableStatus = entry?.status,
                    approveTag = { tag -> withContext(Dispatchers.IO) {
                        services.repository.approveTag(checkNotNull(entry).id,tag)
                    } },
                    libraryEntries = bundle.libraryEntries, onRelatedSeason = { detail = it },
                    onScore = { score -> edit { services.repository.editDetails(anime, score = score, stamp = it) } },
                    onEpisodeChange = { amount -> edit { services.repository.editDetails(anime, episodeChange = amount, stamp = it) } },
                    onStatus = { status -> edit { services.repository.editDetails(anime, status = status, stamp = it) } },
                    onComments = { comments -> edit { services.repository.editDetails(anime, comments = comments, stamp = it) } },
                )
            }
            // Keep form state and work in flight when the panel is closed.
            if (settingsVisited) SettingsScreen(
                services, state, scope, syncing, visible = settingsOpen,
                onBusy = { syncing = it }, onTitleLanguage = onTitleLanguage,
            )
        }
    }

}

@Composable
private fun VaultHeader(
    title: String,
    count: String?,
    pendingSync: Boolean,
    settingsOpen: Boolean,
    onCatalog: (() -> Unit)?,
    onSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onCloseDetail: (() -> Unit)?,
) {
    Column(Modifier.fillMaxWidth().background(VaultSidebar)) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_animevault_brand),
                contentDescription = "AnimeVault",
                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)),
            )
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                count?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (settingsOpen) {
                IconButton(onClick = onCloseSettings) {
                    Icon(Icons.Default.Close, contentDescription = "Zamknij ustawienia")
                }
            } else if (onCloseDetail != null) {
                IconButton(onClick = onCloseDetail) {
                    Icon(Icons.Default.Close, contentDescription = "Zamknij szczegóły")
                }
            } else {
                if (onCatalog != null) {
                    IconButton(onClick = onCatalog) {
                        Icon(Icons.Default.Add, contentDescription = "Dodaj z katalogu", tint = VaultAccent)
                    }
                }
                Box {
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Ustawienia", tint = VaultAccent)
                    }
                    if (pendingSync) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 7.dp)
                                .size(7.dp).background(VaultGold, CircleShape),
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = VaultStroke)
    }
}


internal const val LIBRARY_DEBOUNCE_MS = 120L

/** Changing any input disposes both the pending delay and the old result slot. */
@Composable
internal fun currentSearchResult(
    search: LibraryLookup,
    filters: LibraryFilters,
): LibrarySearchResult? = key(search, filters) {
    produceState<LibrarySearchResult?>(null) {
        if (search.query.isNotBlank()) {
            val started = System.nanoTime()
            if ((search.engine as? LibrarySearchSnapshot)?.cold(search.hybrid) == true) {
                val preview = withContext(Dispatchers.Default) { search.preview(filters, coroutineContext.job) }
                if (preview != null) value = preview
            }
            delay(LIBRARY_DEBOUNCE_MS - (System.nanoTime() - started) / 1_000_000L)
        }
        value = withContext(Dispatchers.Default) { search.resolve(filters, coroutineContext.job) }
    }.value
}
