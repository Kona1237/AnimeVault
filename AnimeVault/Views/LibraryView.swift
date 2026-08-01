import SwiftUI
import SwiftData
import UniformTypeIdentifiers
import AppKit

private func currentAnimeSeason() -> AnimeSeason {
    switch Calendar.current.component(.month, from: Date()) {
    case 1...3: .winter
    case 4...6: .spring
    case 7...9: .summer
    default: .fall
    }
}

private enum LibraryFilter: String, CaseIterable, Identifiable {
    case all = "Wszystkie"
    case watching = "Watching"
    case completed = "Completed"
    case onHold = "On-Hold"
    case dropped = "Dropped"
    case planToWatch = "Plan to Watch"

    var id: String { rawValue }
    var status: String? { self == .all ? nil : rawValue }
}

private enum LibrarySort: String, CaseIterable, Identifiable {
    case updated = "Ostatnio zmienione"
    case scoreDescending = "Ocena malejąco"
    case scoreAscending = "Ocena rosnąco"
    case yearDescending = "Rok: najnowsze"
    case yearAscending = "Rok: najstarsze"
    case title = "Tytuł A–Z"

    var id: String { rawValue }
}

private enum LibraryPresentation: String, CaseIterable, Identifiable {
    case library = "Biblioteka"
    case quickRating = "Szybka ocena"
    case calendar = "Kalendarz"
    case seasonal = "Sezonowe anime"

    var id: String { rawValue }
}

private enum CalendarRangeMode: String, CaseIterable, Identifiable {
    case week = "Najbliższe 7 dni"
    case season = "Cały sezon"
    var id: String { rawValue }
}

private struct AiringDayGroup: Identifiable {
    let day: Date
    let events: [AnimeAiringEvent]
    var id: Date { day }
}

struct LibraryView: View {
    @Environment(\.modelContext) private var modelContext
    @Query(sort: \AnimeEntry.title) private var entries: [AnimeEntry]
    @Query(sort: \ImportLogItem.createdAt, order: .reverse) private var importLogs: [ImportLogItem]
    @Query(sort: \CalendarAiringCache.airingAt) private var cachedAirings: [CalendarAiringCache]

    @AppStorage("titleDisplayStyle") private var titleDisplayStyleRaw = TitleDisplayStyle.english.rawValue
    @State private var filter: LibraryFilter = .all
    @State private var genreFilter = ""
    /// -1 = every score; 0 = not rated; 1...10 = exact rating.
    @State private var scoreFilter = -1
    @State private var sort: LibrarySort = .updated
    @State private var presentation: LibraryPresentation = .library
    @State private var expandedIDs = Set<UUID>()
    @State private var selectedID: UUID?
    @State private var showingAddSheet = false
    @State private var showingExportSheet = false
    @State private var showingLogSheet = false
    @State private var showingMALSync = false
    @State private var showingInspector = true
    @State private var searchText = ""
    @State private var showingFilters = false
    @State private var importReport: MALImportSummary?
    @State private var errorMessage = ""
    @State private var showingError = false
    @State private var isEnrichingImport = false
    @State private var enrichmentMessage = ""
    @State private var airingEvents: [AnimeAiringEvent] = []
    @State private var isLoadingCalendar = false
    @State private var calendarMessage = ""
    @State private var selectedCatalogAnime: UnifiedAnime?
    @State private var calendarCatalog: [Int: UnifiedAnime] = [:]
    @State private var calendarSeason = currentAnimeSeason()
    @State private var calendarYear = Calendar.current.component(.year, from: Date())
    @State private var calendarRange: CalendarRangeMode = .week

    private var titleStyle: TitleDisplayStyle {
        TitleDisplayStyle(rawValue: titleDisplayStyleRaw) ?? .english
    }

    private var availableGenres: [String] {
        Array(Set(entries.flatMap(\.genreItems)))
            .sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
    }

    private var filteredEntries: [AnimeEntry] {
        let filtered = entries.filter { entry in
            let hasStatus = filter.status == nil || entry.status == filter.status
            let hasGenre = genreFilter.isEmpty || entry.genreItems.contains {
                $0.localizedCaseInsensitiveCompare(genreFilter) == .orderedSame
            }
            let hasScore = scoreFilter < 0 || entry.score == scoreFilter
            let query = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
            let aliases = [entry.title, entry.romajiTitle, entry.englishTitle, entry.japaneseTitle, entry.tags].joined(separator: " ")
            let hasQuery = query.isEmpty || aliases.localizedStandardContains(query)
            return hasStatus && hasGenre && hasScore && hasQuery
        }
        return filtered.sorted { lhs, rhs in
            let leftTitle = lhs.title(for: titleStyle)
            let rightTitle = rhs.title(for: titleStyle)
            switch sort {
            case .updated:
                return lhs.lastModified == rhs.lastModified
                    ? leftTitle.localizedCaseInsensitiveCompare(rightTitle) == .orderedAscending
                    : lhs.lastModified > rhs.lastModified
            case .scoreDescending:
                return lhs.score == rhs.score
                    ? leftTitle.localizedCaseInsensitiveCompare(rightTitle) == .orderedAscending
                    : lhs.score > rhs.score
            case .scoreAscending:
                return lhs.score == rhs.score
                    ? leftTitle.localizedCaseInsensitiveCompare(rightTitle) == .orderedAscending
                    : lhs.score < rhs.score
            case .yearDescending:
                return lhs.year == rhs.year
                    ? leftTitle.localizedCaseInsensitiveCompare(rightTitle) == .orderedAscending
                    : lhs.year > rhs.year
            case .yearAscending:
                if lhs.year == 0 { return false }
                if rhs.year == 0 { return true }
                return lhs.year == rhs.year
                    ? leftTitle.localizedCaseInsensitiveCompare(rightTitle) == .orderedAscending
                    : lhs.year < rhs.year
            case .title:
                return leftTitle.localizedCaseInsensitiveCompare(rightTitle) == .orderedAscending
            }
        }
    }

    private var selectedEntry: AnimeEntry? {
        entries.first { $0.uuid == selectedID }
    }

    private var visibleAiringEvents: [AnimeAiringEvent] {
        if presentation == .calendar {
            guard calendarRange == .week else { return airingEvents }
            let now = Date()
            let end = Calendar.current.date(byAdding: .day, value: 7, to: now) ?? now
            return airingEvents.filter { $0.airingAt >= now && $0.airingAt <= end }
        }
        let visibleMALIDs = Set(filteredEntries.compactMap(\.malID))
        return airingEvents.filter { visibleMALIDs.contains($0.malID) }
    }

    private var airingDayGroups: [AiringDayGroup] {
        let grouped = Dictionary(grouping: visibleAiringEvents) {
            Calendar.current.startOfDay(for: $0.airingAt)
        }
        return grouped.keys.sorted().map { day in
            AiringDayGroup(day: day, events: grouped[day, default: []].sorted { $0.airingAt < $1.airingAt })
        }
    }

    var body: some View {
        NavigationSplitView {
            sidebar
        } detail: {
            HSplitView {
                libraryContent
                    .frame(minWidth: 520)
                if showingInspector {
                    Group {
                        if let selectedEntry {
                            EntryDetailView(entry: selectedEntry, titleStyle: titleStyle)
                        } else if let selectedCatalogAnime {
                            CatalogAnimeDetailView(anime: selectedCatalogAnime)
                        } else {
                            ContentUnavailableView("Wybierz anime", systemImage: "sparkles.tv", description: Text("Kliknij wpis w bibliotece, aby zobaczyć dokładny opis."))
                        }
                    }
                    .frame(minWidth: 340, idealWidth: 420)
                }
            }
        }
        .navigationSplitViewStyle(.balanced)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button("Importuj MAL", systemImage: "square.and.arrow.down") { openMALImportPanel() }
                Menu {
                    Button("Uzupełnij brakujące dane") {
                        Task { @MainActor in await enrichMissingCatalogMetadata() }
                    }
                    Button("Odśwież wybrane anime") {
                        Task { @MainActor in await refreshSelectedCatalogMetadata() }
                    }
                    .disabled(selectedEntry?.malID == nil)
                    Button("Odśwież całą bibliotekę") {
                        Task { @MainActor in await refreshAllCatalogMetadata() }
                    }
                    .disabled(entries.compactMap(\.malID).isEmpty)
                } label: {
                    Label("Dane anime", systemImage: "arrow.triangle.2.circlepath")
                }
                .disabled(isEnrichingImport)
                Button("Odśwież kalendarz", systemImage: "calendar.badge.clock") {
                    Task { @MainActor in await refreshAiringCalendar() }
                }
                .disabled(isLoadingCalendar)
                Button("Dodaj anime", systemImage: "plus") { showingAddSheet = true }
                Button("Eksportuj do MAL", systemImage: "square.and.arrow.up") { showingExportSheet = true }
                Button("Synchronizuj MAL", systemImage: "arrow.triangle.2.circlepath.icloud") { showingMALSync = true }
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button("Kopiuj tytuły z aktualnego widoku") { copyVisibleTitles() }
                        .disabled(filteredEntries.isEmpty)
                } label: {
                    Label("Kopiuj tytuły", systemImage: "doc.on.doc")
                }
            }
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showingInspector.toggle()
                } label: {
                    Label(showingInspector ? "Ukryj opis" : "Pokaż opis", systemImage: "sidebar.right")
                }
                .help(showingInspector ? "Ukryj dokładny opis anime" : "Pokaż dokładny opis anime")
            }
        }
        .sheet(isPresented: $showingAddSheet) {
            AddAnimeSheet { entry in selectedID = entry.uuid }
        }
        .sheet(isPresented: $showingExportSheet) {
            ExportMALSheet(entries: entries)
        }
        .sheet(item: $importReport) { report in
            ImportReportSheet(summary: report)
        }
        .sheet(isPresented: $showingLogSheet) {
            ImportLogSheet(items: importLogs)
        }
        .sheet(isPresented: $showingMALSync) {
            MALSyncView()
        }
        .alert("Operacja nie powiodła się", isPresented: $showingError) {
            Button("OK", role: .cancel) { }
        } message: {
            Text(errorMessage)
        }
        .onChange(of: presentation) { _, value in
            if value == .calendar, airingEvents.isEmpty, !isLoadingCalendar {
                Task { @MainActor in await refreshAiringCalendar() }
            }
        }
        .task {
            loadCachedCalendar()
            normalizeCompletedEntries()
            _ = try? MALBackupService.ensureDailyBackup(entries: entries)
        }
    }

    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Anime Vault").font(.title2.bold())
                Text("Twoja lokalna biblioteka").foregroundStyle(.secondary)
            }
            .padding(.horizontal, 12)
            .padding(.top, 12)

            HStack(spacing: 5) {
                TextField("Szukaj w każdym tytule…", text: $searchText)
                    .textFieldStyle(.roundedBorder)
                if !searchText.isEmpty {
                    Button { searchText = "" } label: { Image(systemName: "xmark.circle.fill") }
                        .buttonStyle(.plain).foregroundStyle(.secondary).help("Wyczyść wyszukiwanie")
                }
            }
            .padding(.horizontal, 12)

            Button { withAnimation { showingFilters.toggle() } } label: {
                HStack {
                    Image(systemName: showingFilters ? "chevron.down" : "chevron.right")
                    Label("Filtry i sortowanie", systemImage: "line.3.horizontal.decrease.circle")
                        .font(.headline)
                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            if showingFilters {
                filterControls
                    .padding(.horizontal, 12)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }

            Divider()
            ScrollView(.vertical) {
                LazyVStack(spacing: 3) {
                ForEach(filteredEntries) { entry in
                    Button {
                        selectedID = entry.uuid
                        selectedCatalogAnime = nil
                    } label: {
                    HStack(spacing: 8) {
                        StatusDot(status: entry.status)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(entry.title(for: titleStyle)).lineLimit(1)
                            Text(entry.progressText).font(.caption).foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .clipped()
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(selectedID == entry.uuid ? Color.accentColor.opacity(0.2) : Color.clear, in: RoundedRectangle(cornerRadius: 7))
                    .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        Button("Kopiuj tytuł") { copyTitle(entry.title(for: titleStyle)) }
                        if !entry.englishTitle.isEmpty { Button("Kopiuj tytuł angielski") { copyTitle(entry.englishTitle) } }
                        if !entry.romajiTitle.isEmpty { Button("Kopiuj tytuł romaji") { copyTitle(entry.romajiTitle) } }
                    }
                }
                }
                .padding(.horizontal, 7)
            }

            Divider()
            Button { showingLogSheet = true } label: {
                Label("Błędy importu (\(importLogs.count))", systemImage: "exclamationmark.triangle")
            }
            .buttonStyle(.plain)
            .padding(12)
        }
        .navigationSplitViewColumnWidth(min: 220, ideal: 300, max: 620)
        .clipped()
    }

    private var filterControls: some View {
        VStack(alignment: .leading, spacing: 9) {
            Picker("Status", selection: $filter) {
                ForEach(LibraryFilter.allCases) { item in Text(item.rawValue).tag(item) }
            }
            .pickerStyle(.menu)

            Picker("Gatunek", selection: $genreFilter) {
                Text("Wszystkie gatunki").tag("")
                ForEach(availableGenres, id: \.self) { genre in Text(genre).tag(genre) }
            }
            .pickerStyle(.menu)

            Picker("Ocena", selection: $scoreFilter) {
                Text("Każda ocena").tag(-1)
                Text("Bez oceny").tag(0)
                ForEach(1...10, id: \.self) { score in Text("Ocena: \(score)").tag(score) }
            }
            .pickerStyle(.menu)

            Picker("Sortowanie", selection: $sort) {
                ForEach(LibrarySort.allCases) { item in Text(item.rawValue).tag(item) }
            }
            .pickerStyle(.menu)

            Picker("Tytuły", selection: $titleDisplayStyleRaw) {
                ForEach(TitleDisplayStyle.allCases) { style in Text(style.label).tag(style.rawValue) }
            }
            .pickerStyle(.segmented)
        }
        // Padding is supplied by the collapsible container in the sidebar.
    }

    private var libraryContent: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(presentationTitle)
                        .font(.title2.bold())
                    Text(presentation == .calendar ? "\(visibleAiringEvents.count) najbliższych emisji" : presentation == .seasonal ? "Katalog premier AniList" : "\(filteredEntries.count) anime")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if isLoadingCalendar {
                    ProgressView().controlSize(.small)
                    Text("Pobieranie harmonogramu AniList…").font(.caption).foregroundStyle(.secondary)
                } else if presentation == .calendar, !calendarMessage.isEmpty {
                    Text(calendarMessage)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                } else if isEnrichingImport {
                    ProgressView().controlSize(.small)
                    Text("Pobieranie danych anime…").font(.caption).foregroundStyle(.secondary)
                } else if !enrichmentMessage.isEmpty {
                    Label(enrichmentMessage, systemImage: "checkmark.circle")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer()
                }
                Picker("Widok", selection: $presentation) {
                    Label("Biblioteka", systemImage: "rectangle.grid.1x2").tag(LibraryPresentation.library)
                    Label("Szybka ocena", systemImage: "star.square").tag(LibraryPresentation.quickRating)
                    Label("Kalendarz", systemImage: "calendar").tag(LibraryPresentation.calendar)
                    Label("Sezonowe", systemImage: "sun.max").tag(LibraryPresentation.seasonal)
                }
                .pickerStyle(.segmented)
                .frame(maxWidth: 680)
            }
            .padding()

            if presentation == .calendar {
                airingCalendar
            } else if presentation == .seasonal {
                SeasonalAnimeView(titleStyle: titleStyle, onSelect: selectCatalogAnime)
            } else if filteredEntries.isEmpty {
                ContentUnavailableView(
                    "Brak anime",
                    systemImage: "rectangle.stack.badge.plus",
                    description: Text("Zmień filtry albo dodaj pierwszy wpis.")
                )
            } else if presentation == .library {
                expandedLibrary
            } else {
                quickRatingList
            }
        }
        .frame(minWidth: 550)
    }

    private var presentationTitle: String {
        switch presentation {
        case .library: "Biblioteka"
        case .quickRating: "Szybka edycja ocen"
        case .calendar: "Kalendarz emisji"
        case .seasonal: "Sezonowe anime"
        }
    }

    @ViewBuilder
    private var airingCalendar: some View {
        VStack(spacing: 12) {
            HStack {
                Picker("Sezon", selection: $calendarSeason) {
                    ForEach(AnimeSeason.allCases) { season in Text(season.polishName).tag(season) }
                }
                .frame(width: 170)
                Picker("Rok", selection: $calendarYear) {
                    ForEach((calendarYear - 2)...(calendarYear + 2), id: \.self) { Text(String($0)).tag($0) }
                }
                .frame(width: 120)
                Picker("Zakres", selection: $calendarRange) {
                    ForEach(CalendarRangeMode.allCases) { mode in Text(mode.rawValue).tag(mode) }
                }
                .pickerStyle(.segmented)
                .frame(width: 270)
                Button("Pokaż sezon") { Task { @MainActor in await refreshAiringCalendar() } }
                Spacer()
            }
            .padding(.horizontal)
            calendarResults
        }
    }

    @ViewBuilder
    private var calendarResults: some View {
        if isLoadingCalendar, airingEvents.isEmpty {
            ProgressView("Pobieranie najbliższych odcinków…")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if visibleAiringEvents.isEmpty {
            ContentUnavailableView {
                Label("Brak zaplanowanych emisji", systemImage: "calendar.badge.exclamationmark")
            } description: {
                Text(calendarMessage.isEmpty
                     ? "Kalendarz pokazuje anime ze statusem Watching, dla których AniList podał następną emisję."
                     : calendarMessage)
            } actions: {
                Button("Odśwież kalendarz") {
                    Task { @MainActor in await refreshAiringCalendar() }
                }
            }
        } else {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    ForEach(airingDayGroups) { group in
                        Text(group.day.formatted(.dateTime.weekday(.wide).day().month(.wide)))
                            .font(.headline)
                            .textCase(.uppercase)
                            .foregroundStyle(.secondary)
                        ForEach(group.events) { event in
                            let entry = entries.first(where: { $0.malID == event.malID })
                            CalendarAiringRow(
                                event: event,
                                entry: entry,
                                titleStyle: titleStyle,
                                onSelect: { selectCalendarEvent(event, entry: entry) },
                                onMarkWatched: { if let entry { markAvailableEpisodeWatched(event, for: entry) } }
                            )
                        }
                    }
                }
                .padding(.horizontal)
                .padding(.bottom)
            }
        }
    }

    private var expandedLibrary: some View {
        ScrollView {
            LazyVStack(spacing: 10) {
                ForEach(filteredEntries) { entry in
                    AnimeLibraryRow(
                        entry: entry,
                        title: entry.title(for: titleStyle),
                        selected: selectedID == entry.uuid,
                        expanded: expandedIDs.contains(entry.uuid),
                        onSelect: { selectedID = entry.uuid },
                        onToggleExpansion: { toggleExpansion(for: entry.uuid) }
                    )
                }
            }
            .padding(.horizontal)
            .padding(.bottom)
        }
    }

    private var quickRatingList: some View {
        ScrollView {
            LazyVStack(spacing: 8) {
                ForEach(filteredEntries) { entry in
                    QuickRatingRow(entry: entry, title: entry.title(for: titleStyle))
                }
            }
            .padding(.horizontal)
            .padding(.bottom)
        }
    }

    private func toggleExpansion(for id: UUID) {
        if expandedIDs.contains(id) {
            expandedIDs.remove(id)
        } else {
            expandedIDs.insert(id)
        }
    }

    @MainActor
    private func refreshAiringCalendar() async {
        isLoadingCalendar = true
        calendarMessage = ""
        await AnimeSearchService.shared.clearMemoryCache()
        let libraryMALIDs = Set(entries.compactMap(\.malID))
        async let directResult = AnimeSearchService.shared.fetchAiringCalendar(forMALIDs: Array(libraryMALIDs))
        var seasonEvents: [AnimeAiringEvent] = []
        var seasonError: Error?
        do {
            let schedule = try await AnimeSearchService.shared.fetchSeasonSchedule(year: calendarYear, season: calendarSeason)
            seasonEvents = schedule.filter { libraryMALIDs.contains($0.malID) }
        } catch {
            seasonError = error
        }

        let exact = await directResult
        let interval = calendarSeason.dateInterval(year: calendarYear)
        let exactInSeason = exact.events.filter { interval.contains($0.airingAt) }
        var merged: [String: AnimeAiringEvent] = [:]
        for event in seasonEvents { merged[event.id] = event }
        for event in exactInSeason { merged[event.id] = event }
        let events = merged.values.sorted { $0.airingAt < $1.airingAt }

        if !events.isEmpty {
            airingEvents = events
            saveCalendarCache(events)
            calendarMessage = "\(calendarSeason.polishName) sezon \(calendarYear) · zaktualizowano \(Date().formatted(date: .omitted, time: .shortened))"
        } else if let error = seasonError ?? exact.error {
            calendarMessage = airingEvents.isEmpty ? error.localizedDescription : "Pokazuję zapisane dane lokalne. \(error.localizedDescription)"
        } else {
            airingEvents = []
            calendarMessage = "Brak nadchodzących emisji anime z Twojej biblioteki dla wybranego zakresu."
        }
        isLoadingCalendar = false
    }

    private func selectCatalogAnime(_ anime: UnifiedAnime) {
        if let malID = anime.malID, let entry = entries.first(where: { $0.malID == malID }) {
            selectedID = entry.uuid; selectedCatalogAnime = nil
        } else {
            selectedID = nil; selectedCatalogAnime = anime
        }
        showingInspector = true
    }

    private func selectCalendarEvent(_ event: AnimeAiringEvent, entry: AnimeEntry?) {
        if let entry { selectedID = entry.uuid; selectedCatalogAnime = nil }
        else { selectedID = nil; selectedCatalogAnime = calendarCatalog[event.malID] }
        showingInspector = true
    }

    private func loadCachedCalendar() {
        guard airingEvents.isEmpty else { return }
        airingEvents = cachedAirings.map(AnimeAiringEvent.init(cache:)).sorted { $0.airingAt < $1.airingAt }
        if let newest = cachedAirings.map(\.fetchedAt).max(), !airingEvents.isEmpty {
            calendarMessage = "Dane lokalne · zapisano \(newest.formatted(date: .abbreviated, time: .shortened))"
        }
    }

    private func saveCalendarCache(_ events: [AnimeAiringEvent]) {
        let groups = Dictionary(grouping: events, by: { $0.malID })
        let now = Date()
        var nearestByAnime: [AnimeAiringEvent] = []
        for values in groups.values {
            let future = values.filter { $0.airingAt >= now }
            if let event = (future.isEmpty ? values : future).min(by: { $0.airingAt < $1.airingAt }) {
                nearestByAnime.append(event)
            }
        }
        for event in nearestByAnime {
            if let cached = cachedAirings.first(where: { $0.malID == event.malID }) {
                cached.episode = event.episode; cached.airingAt = event.airingAt; cached.title = event.title
                cached.titleEnglish = event.titleEnglish; cached.romajiTitle = event.romajiTitle
                cached.coverImageURL = event.coverImageURL; cached.fetchedAt = Date()
            } else {
                modelContext.insert(CalendarAiringCache(
                    malID: event.malID, episode: event.episode, airingAt: event.airingAt, title: event.title,
                    titleEnglish: event.titleEnglish, romajiTitle: event.romajiTitle, coverImageURL: event.coverImageURL
                ))
            }
        }
        try? modelContext.save()
    }

    @MainActor
    private func markAvailableEpisodeWatched(_ event: AnimeAiringEvent, for entry: AnimeEntry) {
        let availableEpisode = event.airingAt <= Date() ? event.episode : max(event.episode - 1, 0)
        guard availableEpisode > entry.watchedEpisodes else { return }
        entry.watchedEpisodes = min(availableEpisode, entry.totalEpisodes > 0 ? entry.totalEpisodes : availableEpisode)
        if entry.totalEpisodes > 0, entry.watchedEpisodes >= entry.totalEpisodes {
            entry.status = MALStatus.completed.rawValue
        } else {
            entry.status = MALStatus.watching.rawValue
        }
        entry.markEdited()
        try? modelContext.save()
    }

    private func importMALFile(_ result: Result<URL, Error>) {
        do {
            let url = try result.get()
            let accessed = url.startAccessingSecurityScopedResource()
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
            let data = try Data(contentsOf: url)
            Task { @MainActor in await importAndEnrich(data) }
        } catch {
            errorMessage = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            showingError = true
        }
    }

    private func openMALImportPanel() {
        let panel = NSOpenPanel()
        panel.title = "Wybierz eksport MyAnimeList XML"
        panel.allowedContentTypes = [.xml]
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        panel.begin { response in
            guard response == .OK, let url = panel.url else { return }
            importMALFile(.success(url))
        }
    }

    @MainActor
    private func importAndEnrich(_ data: Data) async {
        do {
            let summary = try MALXMLImportService.importData(data, into: modelContext)
            importReport = summary
            await enrichImportedAnime(summary)
        } catch {
            errorMessage = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            showingError = true
        }
    }

    @MainActor
    private func enrichImportedAnime(_ summary: MALImportSummary) async {
        let IDs = summary.processedMALIDs.filter { malID in
            entries.first(where: { $0.malID == malID })?.metadataFetched == false
        }
        await enrichCatalogMetadata(forMALIDs: IDs, alreadyFetchedMessage: "Metadane dla zaimportowanych wpisów były już pobrane.")
    }

    @MainActor
    private func enrichMissingCatalogMetadata() async {
        let ids = entries.compactMap { entry -> Int? in
            guard !entry.metadataFetched, let id = entry.malID, id > 0 else { return nil }
            return id
        }
        await enrichCatalogMetadata(forMALIDs: ids, alreadyFetchedMessage: "Nie ma wpisów wymagających pobrania metadanych.")
    }

    @MainActor
    private func refreshSelectedCatalogMetadata() async {
        guard let malID = selectedEntry?.malID else {
            enrichmentMessage = "Wybierz anime posiadające MAL ID."
            return
        }
        await enrichCatalogMetadata(
            forMALIDs: [malID],
            alreadyFetchedMessage: "Wybrane anime nie ma MAL ID.",
            forceRefresh: true
        )
    }

    @MainActor
    private func refreshAllCatalogMetadata() async {
        await enrichCatalogMetadata(
            forMALIDs: entries.compactMap(\.malID),
            alreadyFetchedMessage: "Biblioteka nie zawiera wpisów z MAL ID.",
            forceRefresh: true
        )
    }

    @MainActor
    private func enrichCatalogMetadata(
        forMALIDs malIDs: [Int],
        alreadyFetchedMessage: String,
        forceRefresh: Bool = false
    ) async {
        let ids = Array(Set(malIDs)).sorted()
        guard !ids.isEmpty else {
            enrichmentMessage = alreadyFetchedMessage
            return
        }

        isEnrichingImport = true
        enrichmentMessage = "Pobieranie metadanych dla \(ids.count) anime…"
        if forceRefresh { await AnimeSearchService.shared.clearMemoryCache() }
        let metadata = await AnimeSearchService.shared.fetchMetadata(forMALIDs: ids)
        for entry in entries {
            guard let malID = entry.malID, let anime = metadata.animeByMALID[malID] else { continue }
            applyCatalogMetadata(anime, to: entry)
        }
        do {
            try modelContext.save()
            enrichmentMessage = "Pobrano dane dla \(metadata.animeByMALID.count) z \(ids.count) anime."
            if forceRefresh, !metadata.animeByMALID.isEmpty {
                enrichmentMessage += " Puste pola nie zostały obecnie zwrócone przez serwisy."
            }
            if !metadata.unresolvedMALIDs.isEmpty {
                enrichmentMessage += " Nie znaleziono metadanych dla \(metadata.unresolvedMALIDs.count)."
            }
        } catch {
            enrichmentMessage = "Pobrano dane, ale nie udało się ich zapisać: \(error.localizedDescription)"
        }
        isEnrichingImport = false
    }

    /// Keeps user-owned MAL list fields untouched: status, progress, score, dates,
    /// comments and tags are never overwritten by catalog enrichment.
    @MainActor
    private func applyCatalogMetadata(_ anime: UnifiedAnime, to entry: AnimeEntry) {
        if let value = anime.romajiTitle, !value.isEmpty { entry.romajiTitle = value }
        if let value = anime.titleEnglish, !value.isEmpty { entry.englishTitle = value }
        if let value = anime.titleJapanese, !value.isEmpty { entry.japaneseTitle = value }
        if let value = anime.mediaType, !value.isEmpty { entry.mediaType = value }
        if let value = anime.episodes, value >= 0 { entry.totalEpisodes = value }
        if !anime.genres.isEmpty { entry.genres = anime.genres.joined(separator: "|") }
        if !anime.themes.isEmpty { entry.themes = anime.themes.joined(separator: "|") }
        if let value = anime.image, !value.isEmpty { entry.coverImageURL = value }
        if let value = anime.bannerImage, !value.isEmpty { entry.bannerImageURL = value }
        if let value = anime.synopsis, !value.isEmpty { entry.synopsis = value }
        if let value = anime.year, value > 0 { entry.year = value }
        if let value = anime.startDate, !value.isEmpty { entry.releaseDate = value }
        if let value = anime.studios.first, !value.isEmpty { entry.studio = value }
        entry.metadataFetched = true
        entry.normalizeCompletedProgress()
    }

    private func copyVisibleTitles() {
        let titles = filteredEntries.map { $0.title(for: titleStyle) }.joined(separator: "\n")
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(titles, forType: .string)
    }

    private func normalizeCompletedEntries() {
        var changed = false
        for entry in entries
        where entry.malStatus == .completed && entry.totalEpisodes > 0 && entry.watchedEpisodes != entry.totalEpisodes {
            entry.normalizeCompletedProgress()
            entry.markEdited()
            changed = true
        }
        if changed { try? modelContext.save() }
    }

    private func copyTitle(_ title: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(title, forType: .string)
    }
}

private struct AnimeLibraryRow: View {
    let entry: AnimeEntry
    let title: String
    let selected: Bool
    let expanded: Bool
    let onSelect: () -> Void
    let onToggleExpansion: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top, spacing: 14) {
                AnimePoster(urlString: entry.coverImageURL, width: 84, height: 118, cornerRadius: 12)
                VStack(alignment: .leading, spacing: 9) {
                    HStack(spacing: 8) {
                        Text(title)
                            .font(.headline)
                            .lineLimit(1)
                            .layoutPriority(1)
                        ScorePill(score: entry.score)
                        Text(entry.genreItems.prefix(3).joined(separator: " · "))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                        Spacer(minLength: 2)
                        Button(action: onToggleExpansion) {
                            Image(systemName: expanded ? "chevron.up.circle.fill" : "chevron.down.circle")
                                .font(.title3)
                        }
                        .buttonStyle(.plain)
                        .help(expanded ? "Zwiń informacje" : "Pokaż więcej informacji")
                    }
                    HStack(spacing: 9) {
                        StatusBadge(status: entry.status)
                        Label(entry.progressText, systemImage: "play.rectangle")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        if let releaseDate = entry.releaseDateDisplay {
                            Label(releaseDate, systemImage: "calendar")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        } else if entry.year > 0 {
                            Label(String(entry.year), systemImage: "calendar")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    if !entry.englishTitle.isEmpty, entry.englishTitle != title {
                        Text(entry.englishTitle)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
            .onTapGesture(perform: onSelect)

            if expanded {
                Divider().padding(.vertical, 12)
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 14) {
                        if !entry.mediaType.isEmpty { Label(entry.mediaType, systemImage: "film") }
                        if !entry.studio.isEmpty { Label(entry.studio, systemImage: "building.2") }
                        if !entry.themes.isEmpty { Label(entry.themes, systemImage: "tag") }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    if !entry.synopsis.isEmpty {
                        Text(entry.synopsis)
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .lineLimit(4)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(14)
        .background(selected ? Color.accentColor.opacity(0.12) : Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 16))
        .overlay {
            RoundedRectangle(cornerRadius: 16)
                .stroke(selected ? Color.accentColor : Color.primary.opacity(0.07), lineWidth: selected ? 1.5 : 1)
        }
    }
}

private struct QuickRatingRow: View {
    @Bindable var entry: AnimeEntry
    let title: String

    var body: some View {
        HStack(spacing: 14) {
            AnimePoster(urlString: entry.coverImageURL, width: 56, height: 78, cornerRadius: 9)
            Text(title)
                .font(.headline)
                .lineLimit(2)
                .frame(minWidth: 150, maxWidth: .infinity, alignment: .leading)
            ScorePill(score: entry.score)
            ScoreEditor(entry: entry)
                .frame(width: 300, alignment: .trailing)
        }
        .padding(10)
        .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 12))
    }
}

private struct CalendarAiringRow: View {
    let event: AnimeAiringEvent
    let entry: AnimeEntry?
    let titleStyle: TitleDisplayStyle
    let onSelect: () -> Void
    let onMarkWatched: () -> Void

    private var availableEpisode: Int {
        event.airingAt <= Date() ? event.episode : max(event.episode - 1, 0)
    }

    private var isCaughtUp: Bool {
        availableEpisode <= 0 || (entry?.watchedEpisodes ?? 0) >= availableEpisode
    }

    var body: some View {
        HStack(spacing: 14) {
            AnimePoster(
                urlString: event.coverImageURL ?? entry?.coverImageURL ?? "",
                width: 64,
                height: 90,
                cornerRadius: 10
            )
            VStack(alignment: .leading, spacing: 7) {
                Text(event.title(for: titleStyle))
                    .font(.headline)
                    .lineLimit(2)
                Label("Następny: odcinek \(event.episode)", systemImage: "play.rectangle.on.rectangle")
                    .font(.subheadline.weight(.semibold))
                Label(event.airingAt.formatted(date: .abbreviated, time: .shortened), systemImage: "clock")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                if let entry {
                    Text("Postęp: \(entry.progressText)").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text("Poza lokalną biblioteką").font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer()
            Button(action: onMarkWatched) {
                if isCaughtUp {
                    Label("Na bieżąco", systemImage: "checkmark.circle.fill")
                } else {
                    Label("Obejrzałem do \(availableEpisode)", systemImage: "checkmark.circle")
                }
            }
            .buttonStyle(.borderedProminent)
            .disabled(entry == nil || isCaughtUp)
            .help(event.airingAt > Date()
                  ? "Oznacza jako obejrzany ostatni już wyemitowany odcinek."
                  : "Oznacza ten odcinek jako obejrzany.")
        }
        .contentShape(Rectangle())
        .onTapGesture(perform: onSelect)
        .padding(12)
        .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 14))
        .overlay {
            RoundedRectangle(cornerRadius: 14)
                .stroke(Color.primary.opacity(0.07), lineWidth: 1)
        }
    }
}

private struct AnimePoster: View {
    let urlString: String
    let width: CGFloat
    let height: CGFloat
    let cornerRadius: CGFloat

    var body: some View {
        Group {
            if let url = URL(string: urlString), !urlString.isEmpty {
                AsyncImage(url: url) { image in
                    image.resizable().scaledToFill()
                } placeholder: {
                    Rectangle().fill(.quaternary).overlay { ProgressView().controlSize(.small) }
                }
            } else {
                Rectangle()
                    .fill(.quaternary)
                    .overlay { Image(systemName: "sparkles.tv").foregroundStyle(.secondary) }
            }
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
    }
}

private struct ScorePill: View {
    let score: Int

    var body: some View {
        Text(score > 0 ? "★ \(score)" : "—")
            .font(.caption.bold())
            .foregroundStyle(score > 0 ? Color.orange : Color.secondary)
            .padding(.horizontal, 8)
            .padding(.vertical, 5)
            .background(score > 0 ? Color.orange.opacity(0.12) : Color.secondary.opacity(0.1), in: Capsule())
    }
}

private struct StatusDot: View {
    let status: String

    var body: some View {
        Circle()
            .fill(status == MALStatus.completed.rawValue ? .green : status == MALStatus.watching.rawValue ? .blue : .secondary)
            .frame(width: 8, height: 8)
    }
}

private struct StatusBadge: View {
    let status: String

    var body: some View {
        Text(status)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(.tint)
            .padding(.horizontal, 7)
            .padding(.vertical, 4)
            .background(Color.accentColor.opacity(0.1), in: Capsule())
    }
}
