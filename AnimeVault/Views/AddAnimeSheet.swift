import SwiftUI
import SwiftData
import AppKit

private enum AnimeSearchMode: String, CaseIterable, Identifiable {
    case aggregate = "Wszystkie źródła"
    case fallback = "Automatyczny fallback"
    case anilist = "Tylko AniList"
    case jikan = "Tylko Jikan"
    case kitsu = "Tylko Kitsu"
    case mal = "Tylko MyAnimeList"

    var id: String { rawValue }

    var source: AnimeSource? {
        switch self {
        case .aggregate, .fallback: nil
        case .anilist: .anilist
        case .jikan: .jikan
        case .kitsu: .kitsu
        case .mal: .mal
        }
    }

    var helperText: String {
        switch self {
        case .aggregate:
            "Wysyła równolegle publiczne zapytania do AniList, Jikan i Kitsu; scalone wyniki są deduplikowane. Official MAL wybierz osobno po ustawieniu MAL_CLIENT_ID."
        case .fallback:
            "AniList → Jikan → Kitsu. Kolejne źródło jest używane tylko, gdy poprzednie nie zwróci wyniku."
        case .mal:
            "Wymaga zmiennej MAL_CLIENT_ID w schemacie uruchomienia Xcode."
        case .anilist, .jikan, .kitsu:
            "Publiczne wyszukiwanie katalogu — bez logowania."
        }
    }
}

@MainActor
private final class AnimeSearchViewModel: ObservableObject {
    @Published var query = ""
    @Published var mode: AnimeSearchMode = .aggregate
    @Published var results: [AnimeSearchResult] = []
    @Published var isSearching = false
    @Published var errorMessage = ""
    @Published var providerMessage = ""
    private var searchTask: Task<Void, Never>?

    var shortErrorMessage: String {
        let oneLine = errorMessage.replacingOccurrences(of: "\n", with: " ")
        return oneLine.count > 260 ? String(oneLine.prefix(260)) + "…" : oneLine
    }

    func search() {
        let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return }
        guard value.count <= 200, !value.contains("Translated Report"), !value.contains("Thread 0::") else {
            errorMessage = "Wpisz tytuł anime zamiast raportu diagnostycznego. Maksymalna długość zapytania to 200 znaków."
            results = []
            return
        }
        searchTask?.cancel()
        isSearching = true
        errorMessage = ""
        providerMessage = ""
        let selectedMode = mode
        searchTask = Task { [weak self] in
            guard let self else { return }
            do {
                switch selectedMode {
                case .aggregate:
                    let aggregate = await AnimeSearchService.shared.aggregateSearch(query: value)
                    guard !Task.isCancelled else { return }
                    results = aggregate.anime.map(AnimeSearchResult.init)
                    providerMessage = Self.message(for: aggregate.failures)
                    if results.isEmpty {
                        errorMessage = providerMessage.isEmpty
                            ? "Żadne źródło nie znalazło anime dla „\(value)”."
                            : "Nie udało się pobrać wyników. \(providerMessage)"
                    }
                case .fallback:
                    results = try await AnimeSearchService.shared.search(value)
                default:
                    guard let source = selectedMode.source else { return }
                    let anime = try await AnimeSearchService.shared.searchAnime(query: value, source: source)
                    guard !Task.isCancelled else { return }
                    results = anime.map(AnimeSearchResult.init)
                    if results.isEmpty {
                        errorMessage = "Nie znaleziono anime dla „\(value)” w \(source.displayName)."
                    }
                }
            } catch {
                guard !Task.isCancelled else { return }
                errorMessage = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
                results = []
            }
            guard !Task.isCancelled else { return }
            isSearching = false
        }
    }

    private static func message(for failures: [AnimeSource: AnimeAPIError]) -> String {
        let visibleFailures = failures.filter { source, error in
            if source == .mal, case .invalidConfiguration = error { return false }
            return true
        }
        guard !visibleFailures.isEmpty else { return "" }
        return visibleFailures
            .sorted { $0.key.displayName < $1.key.displayName }
            .map { item in
                switch item.value {
                case .serverUnavailable, .timeout, .rateLimited:
                    return "\(item.key.displayName) chwilowo nie odpowiada. Wyniki z pozostałych źródeł nadal działają."
                default:
                    let description = item.value.errorDescription ?? "błąd połączenia"
                    return "\(item.key.displayName): \(description)"
                }
            }
            .joined(separator: "\n")
    }
}

struct AddAnimeSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Query private var existingEntries: [AnimeEntry]
    @StateObject private var viewModel = AnimeSearchViewModel()
    @State private var selectedIDs = Set<String>()
    @State private var addedIDs = Set<String>()
    @State private var summary = ""
    let onAdded: (AnimeEntry) -> Void

    var body: some View {
        VStack(spacing: 16) {
            Text("Dodaj anime")
                .font(.title2.bold())
            HStack {
                TextField("Nazwa anime", text: $viewModel.query)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit { viewModel.search() }
                Button("Szukaj", action: viewModel.search)
                    .disabled(viewModel.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || viewModel.isSearching)
            }
            Picker("Źródło", selection: $viewModel.mode) {
                ForEach(AnimeSearchMode.allCases) { mode in
                    Text(mode.rawValue).tag(mode)
                }
            }
            .pickerStyle(.menu)
            .frame(maxWidth: .infinity, alignment: .leading)
            Text(viewModel.mode.helperText)
                .font(.caption)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)

            if viewModel.isSearching {
                ProgressView("Wyszukiwanie…")
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if !viewModel.errorMessage.isEmpty {
                VStack(spacing: 12) {
                    ContentUnavailableView("Wyszukiwanie niedostępne", systemImage: "wifi.exclamationmark", description: Text(viewModel.shortErrorMessage))
                    Button("Kopiuj pełny komunikat", systemImage: "doc.on.doc") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(viewModel.errorMessage, forType: .string)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if !viewModel.results.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    if !viewModel.providerMessage.isEmpty {
                        Label("Część źródeł nie odpowiedziała — pokazuję dostępne wyniki.", systemImage: "exclamationmark.triangle.fill")
                            .font(.caption)
                            .foregroundStyle(.orange)
                        Text(viewModel.providerMessage)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                    }
                    List(viewModel.results) { result in
                        SearchResultRow(
                            result: result,
                            selected: selectedIDs.contains(result.id),
                            alreadyAdded: addedIDs.contains(result.id),
                            toggle: { toggle(result.id) },
                            add: { addOne(result) }
                        )
                    }
                }
            } else {
                ContentUnavailableView("Wyszukaj anime", systemImage: "magnifyingglass", description: Text("Przy wielu dopasowaniach wybierzesz właściwy tytuł z listy."))
            }

            HStack {
                if !summary.isEmpty { Text(summary).font(.caption).foregroundStyle(.secondary) }
                Spacer()
                Button("Dodaj zaznaczone (\(selectedIDs.count))") { addSelected() }
                    .disabled(selectedIDs.isEmpty)
                Button("Zamknij") { dismiss() }
            }
        }
        .padding(20)
        .frame(width: 650, height: 560)
        .onChange(of: viewModel.results) { _, results in
            let visible = Set(results.map(\.id))
            selectedIDs.formIntersection(visible)
        }
    }

    private func add(_ result: AnimeSearchResult) -> AnimeEntry {
        let entry: AnimeEntry
        if let malID = result.malID, let found = existingEntries.first(where: { $0.malID == malID }) {
            entry = found
            applyMetadata(result, to: entry)
        } else {
            entry = AnimeEntry(
                malID: result.malID,
                title: result.title,
                romajiTitle: result.romajiTitle,
                englishTitle: result.englishTitle,
                japaneseTitle: result.japaneseTitle,
                mediaType: result.mediaType,
                totalEpisodes: result.episodes,
                genres: result.genres.joined(separator: "|"),
                themes: result.themes.joined(separator: "|"),
                coverImageURL: result.coverImageURL,
                bannerImageURL: result.bannerImageURL,
                synopsis: result.synopsis,
                season: result.season,
                year: result.year,
                releaseDate: result.releaseDate,
                studio: result.studio,
                metadataFetched: true,
                needsMALExport: true
            )
            modelContext.insert(entry)
        }
        entry.markEdited()
        try? modelContext.save()
        onAdded(entry)
        addedIDs.insert(result.id)
        selectedIDs.remove(result.id)
        return entry
    }

    private func toggle(_ id: String) {
        if selectedIDs.contains(id) { selectedIDs.remove(id) } else if !addedIDs.contains(id) { selectedIDs.insert(id) }
    }

    private func addOne(_ result: AnimeSearchResult) {
        _ = add(result)
        summary = "Dodano „\(result.title)”. Możesz wybrać kolejne anime."
    }

    private func addSelected() {
        let chosen = viewModel.results.filter { selectedIDs.contains($0.id) }
        chosen.forEach { _ = add($0) }
        summary = "Dodano lub zaktualizowano \(chosen.count) anime."
    }

    private func applyMetadata(_ result: AnimeSearchResult, to entry: AnimeEntry) {
        entry.title = result.title
        entry.romajiTitle = result.romajiTitle
        entry.englishTitle = result.englishTitle
        entry.japaneseTitle = result.japaneseTitle
        entry.mediaType = result.mediaType
        entry.totalEpisodes = result.episodes
        entry.genres = result.genres.joined(separator: "|")
        entry.themes = result.themes.joined(separator: "|")
        entry.coverImageURL = result.coverImageURL
        entry.bannerImageURL = result.bannerImageURL
        entry.synopsis = result.synopsis
        entry.season = result.season
        entry.year = result.year
        entry.releaseDate = result.releaseDate
        entry.studio = result.studio
        entry.metadataFetched = true
    }
}

private struct SearchResultRow: View {
    let result: AnimeSearchResult
    let selected: Bool
    let alreadyAdded: Bool
    let toggle: () -> Void
    let add: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Button(action: toggle) {
                Image(systemName: alreadyAdded ? "checkmark.circle.fill" : selected ? "checkmark.square.fill" : "square")
                    .foregroundStyle(alreadyAdded ? .green : selected ? Color.accentColor : .secondary)
                    .font(.title3)
            }
            .buttonStyle(.plain)
            .disabled(alreadyAdded)
            poster
                .frame(width: 48, height: 70)
                .clipShape(RoundedRectangle(cornerRadius: 7))
            VStack(alignment: .leading, spacing: 4) {
                Text(result.title).font(.headline)
                Text([result.mediaType, result.episodes > 0 ? "\(result.episodes) odc." : nil].compactMap { $0 }.joined(separator: " · "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                if let malID = result.malID {
                    Text("MAL ID: \(malID) · \(result.source.displayName)")
                        .font(.caption)
                        .foregroundStyle(.green)
                } else {
                    Label("Brak potwierdzonego MAL ID — eksport pominie wpis", systemImage: "exclamationmark.triangle.fill")
                        .font(.caption)
                        .foregroundStyle(.red)
                }
            }
            Spacer()
            Button(alreadyAdded ? "Dodano" : "Dodaj", action: add).disabled(alreadyAdded)
        }
        .padding(.vertical, 3)
    }

    @ViewBuilder
    private var poster: some View {
        if let url = URL(string: result.coverImageURL), !result.coverImageURL.isEmpty {
            AsyncImage(url: url) { image in image.resizable().scaledToFill() } placeholder: { Rectangle().fill(.quaternary) }
        } else {
            Rectangle().fill(.quaternary).overlay { Image(systemName: "sparkles.tv") }
        }
    }
}
