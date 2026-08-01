import SwiftUI
import SwiftData
import AppKit

struct SeasonKey: Hashable, Identifiable {
    let year: Int
    let season: AnimeSeason
    var id: String { "\(year)-\(season.rawValue)" }
    var title: String { "\(season.polishName) sezon \(year)" }
}

@MainActor
final class SeasonalAnimeStore: ObservableObject {
    static let shared = SeasonalAnimeStore()
    @Published var loading = Set<SeasonKey>()
    @Published var cache: [SeasonKey: [UnifiedAnime]] = [:]
    @Published var errors: [SeasonKey: String] = [:]

    func load(_ key: SeasonKey, force: Bool = false) {
        guard force || cache[key] == nil else { return }
        guard !loading.contains(key) else { return }
        loading.insert(key)
        errors[key] = nil
        Task { @MainActor in
            if force { await AnimeSearchService.shared.clearMemoryCache() }
            do { cache[key] = try await AnimeSearchService.shared.fetchSeason(year: key.year, season: key.season) }
            catch { errors[key] = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription }
            loading.remove(key)
        }
    }
}

struct SeasonalAnimeView: View {
    @Environment(\.modelContext) private var modelContext
    @Query private var entries: [AnimeEntry]
    @StateObject private var store = SeasonalAnimeStore.shared
    @State private var expanded = Set<SeasonKey>()
    @State private var confirmation = ""
    let titleStyle: TitleDisplayStyle
    let onSelect: (UnifiedAnime) -> Void

    private var seasons: [SeasonKey] {
        let year = Calendar.current.component(.year, from: Date())
        return [year + 1, year, year - 1].flatMap { value in
            AnimeSeason.allCases.reversed().map { SeasonKey(year: value, season: $0) }
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 12) {
                if !confirmation.isEmpty {
                    Label(confirmation, systemImage: "checkmark.circle.fill")
                        .foregroundStyle(.green).frame(maxWidth: .infinity, alignment: .leading)
                }
                ForEach(seasons) { key in
                    VStack(spacing: 8) {
                        HStack {
                            Button { toggle(key) } label: {
                                HStack {
                                    Image(systemName: expanded.contains(key) ? "chevron.down" : "chevron.right")
                                    Label(key.title, systemImage: "sun.max.fill").font(.headline)
                                    Spacer()
                                    if let count = store.cache[key]?.count { Text("\(count) anime").foregroundStyle(.secondary) }
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            Button { store.load(key, force: true) } label: {
                                Image(systemName: "arrow.clockwise")
                            }
                            .buttonStyle(.borderless)
                            .help("Pobierz świeże dane tego sezonu")
                        }
                        .padding(.vertical, 6)
                        if expanded.contains(key) { seasonContent(key) }
                    }
                    .padding(14)
                    .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 14))
                }
            }
            .padding()
        }
    }

    @ViewBuilder
    private func seasonContent(_ key: SeasonKey) -> some View {
        if store.loading.contains(key) {
            ProgressView("Pobieranie sezonu z AniList…").padding()
        } else if let error = store.errors[key] {
            ContentUnavailableView("Nie udało się pobrać sezonu", systemImage: "wifi.exclamationmark", description: Text(error))
                .frame(minHeight: 150)
        } else if let anime = store.cache[key] {
            LazyVStack(spacing: 10) {
                ForEach(anime) { item in
                    SeasonalAnimeRow(
                        anime: item,
                        titleStyle: titleStyle,
                        existing: existingEntry(for: item),
                        open: { onSelect(item) }
                    ) { status in add(item, status: status) }
                }
            }
            .padding(.top, 10)
        }
    }

    private func toggle(_ key: SeasonKey) {
        withAnimation {
            if expanded.contains(key) { expanded.remove(key) }
            else { expanded.insert(key); store.load(key) }
        }
    }

    private func existingEntry(for anime: UnifiedAnime) -> AnimeEntry? {
        if let malID = anime.malID, let found = entries.first(where: { $0.malID == malID }) { return found }
        return entries.first { $0.year == anime.year && $0.title.localizedCaseInsensitiveCompare(anime.title) == .orderedSame }
    }

    private func add(_ anime: UnifiedAnime, status: MALStatus) {
        if let existing = existingEntry(for: anime) {
            existing.setStatus(status)
            confirmation = "Zmieniono status: \(existing.displayTitle) → \(status.rawValue)"
        } else {
            let entry = AnimeEntry(
                malID: anime.malID, title: anime.title, romajiTitle: anime.romajiTitle ?? anime.title,
                englishTitle: anime.titleEnglish ?? "", japaneseTitle: anime.titleJapanese ?? "", mediaType: anime.mediaType ?? "", totalEpisodes: anime.episodes ?? 0,
                status: status, genres: anime.genres.joined(separator: "|"), themes: anime.themes.joined(separator: "|"),
                coverImageURL: anime.image ?? "", bannerImageURL: anime.bannerImage ?? "", synopsis: anime.synopsis ?? "",
                season: "", year: anime.year ?? 0, releaseDate: anime.startDate, studio: anime.studios.first ?? "",
                metadataFetched: true, needsMALExport: true
            )
            modelContext.insert(entry)
            confirmation = "Dodano: \(entry.displayTitle) → \(status.rawValue)"
        }
        try? modelContext.save()
    }
}

private struct SeasonalAnimeRow: View {
    let anime: UnifiedAnime
    let titleStyle: TitleDisplayStyle
    let existing: AnimeEntry?
    let open: () -> Void
    let add: (MALStatus) -> Void

    private var displayedTitle: String {
        switch titleStyle {
        case .english: anime.titleEnglish ?? anime.romajiTitle ?? anime.title
        case .romaji: anime.romajiTitle ?? anime.titleEnglish ?? anime.title
        }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            AsyncImage(url: anime.image.flatMap(URL.init(string:))) { image in image.resizable().scaledToFill() } placeholder: { Rectangle().fill(.quaternary) }
                .frame(width: 70, height: 98).clipShape(RoundedRectangle(cornerRadius: 9))
            VStack(alignment: .leading, spacing: 5) {
                Text(displayedTitle).font(.headline).textSelection(.enabled)
                if anime.title != displayedTitle { Text(anime.title).font(.caption).foregroundStyle(.secondary) }
                Text([anime.mediaType, anime.episodes.map { "\($0) odc." }, anime.startDate].compactMap { $0 }.joined(separator: " · "))
                    .font(.caption).foregroundStyle(.secondary)
                if let episode = anime.nextAiringEpisode, let date = anime.nextAiringAt {
                    Label("Odcinek \(episode) · \(date.formatted(date: .abbreviated, time: .shortened))", systemImage: "calendar.badge.clock")
                        .font(.caption.weight(.medium)).foregroundStyle(.blue)
                } else if anime.status == "RELEASING" {
                    Label("Emisja trwa — AniList nie podał kolejnej daty", systemImage: "calendar")
                        .font(.caption).foregroundStyle(.secondary)
                }
                Text(anime.genres.prefix(4).joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
                if let synopsis = anime.synopsis { Text(synopsis).font(.caption).foregroundStyle(.secondary).lineLimit(2) }
            }
            Spacer()
            if let existing {
                Label(existing.status, systemImage: "checkmark.circle.fill").font(.caption).foregroundStyle(.green)
            } else {
                VStack {
                    Button("Dodaj jako Dropped") { add(.dropped) }
                    Menu("Inny status") {
                        ForEach(MALStatus.allCases) { status in Button(status.rawValue) { add(status) } }
                    }
                }
            }
        }
        .padding(10)
        .background(.background.opacity(0.55), in: RoundedRectangle(cornerRadius: 12))
        .contentShape(Rectangle())
        .onTapGesture(perform: open)
        .contextMenu {
            Button("Pokaż informacje") { open() }
            Button("Kopiuj tytuł") { copy(displayedTitle) }
            if let romaji = anime.romajiTitle { Button("Kopiuj tytuł romaji") { copy(romaji) } }
        }
    }

    private func copy(_ value: String) {
        NSPasteboard.general.clearContents(); NSPasteboard.general.setString(value, forType: .string)
    }
}

struct CatalogAnimeDetailView: View {
    let anime: UnifiedAnime

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                AsyncImage(url: anime.image.flatMap(URL.init(string:))) { image in image.resizable().scaledToFit() } placeholder: { Rectangle().fill(.quaternary) }
                    .frame(maxWidth: .infinity).frame(height: 300).clipShape(RoundedRectangle(cornerRadius: 14))
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(anime.title).font(.largeTitle.bold())
                        if let romaji = anime.romajiTitle, romaji != anime.title { Text(romaji).font(.title3).foregroundStyle(.secondary) }
                    }
                    Spacer()
                    Button("Kopiuj tytuł", systemImage: "doc.on.doc") {
                        NSPasteboard.general.clearContents(); NSPasteboard.general.setString(anime.title, forType: .string)
                    }
                }
                Text([anime.mediaType, anime.episodes.map { "\($0) odc." }, anime.startDate, anime.status].compactMap { $0 }.joined(separator: " · "))
                    .foregroundStyle(.secondary)
                if !anime.genres.isEmpty { Text(anime.genres.joined(separator: " · ")).font(.headline) }
                if !anime.studios.isEmpty { Label(anime.studios.joined(separator: ", "), systemImage: "building.2") }
                if let synopsis = anime.synopsis { Divider(); Text(synopsis).frame(maxWidth: .infinity, alignment: .leading) }
            }
            .padding(22)
            .textSelection(.enabled)
        }
    }
}
