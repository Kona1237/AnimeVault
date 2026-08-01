import Foundation

/// UI-facing compatibility model. The richer `UnifiedAnime` is used internally by
/// the provider layer; this preserves the fields expected by the SwiftData UI.
struct AnimeSearchResult: Identifiable, Hashable, Sendable {
    let id: String
    let source: AnimeSource
    let malID: Int?
    let title: String
    let romajiTitle: String
    let englishTitle: String
    let japaneseTitle: String
    let mediaType: String
    let episodes: Int
    let genres: [String]
    let themes: [String]
    let coverImageURL: String
    let bannerImageURL: String
    let synopsis: String
    let season: String
    let year: Int
    let releaseDate: String?
    let studio: String

    init(_ anime: UnifiedAnime) {
        id = "\(anime.source.rawValue)-\(anime.id)"
        source = anime.source
        malID = anime.malID
        title = anime.title
        romajiTitle = anime.romajiTitle ?? anime.title
        englishTitle = anime.titleEnglish ?? ""
        japaneseTitle = anime.titleJapanese ?? ""
        mediaType = anime.mediaType ?? ""
        episodes = anime.episodes ?? 0
        genres = anime.genres
        themes = anime.themes
        coverImageURL = anime.image ?? ""
        bannerImageURL = anime.bannerImage ?? ""
        synopsis = anime.synopsis ?? ""
        season = ""
        year = anime.year ?? 0
        releaseDate = anime.startDate
        studio = anime.studios.first ?? ""
    }
}

enum AnimeSearchError: LocalizedError {
    case unavailable
    case noResults

    var errorDescription: String? {
        switch self {
        case .unavailable: "Nie udało się połączyć z AniList, Jikan ani Kitsu."
        case .noResults: "Nie znaleziono anime dla podanej nazwy."
        }
    }
}

/// The Add Anime screen retains the product requirement's fallback chain:
/// AniList → Jikan → Kitsu. The generic provider service also exposes official MAL
/// and aggregate multi-source search for future screens or a local HTTP endpoint.
actor AnimeSearchService {
    static let shared = AnimeSearchService()
    private let providerService: AnimeProviderService

    init(providerService: AnimeProviderService = .shared) {
        self.providerService = providerService
    }

    func search(_ query: String, limit: Int = 12) async throws -> [AnimeSearchResult] {
        let cleaned = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { throw AnimeSearchError.noResults }

        var hadProviderFailure = false
        for source in [AnimeSource.anilist, .jikan, .kitsu] {
            do {
                let results = try await providerService.searchAnime(query: cleaned, source: source, limit: limit)
                if !results.isEmpty { return results.map(AnimeSearchResult.init) }
            } catch {
                hadProviderFailure = true
            }
        }
        throw hadProviderFailure ? AnimeSearchError.unavailable : AnimeSearchError.noResults
    }

    func searchAnime(query: String, source: AnimeSource, limit: Int = 12) async throws -> [UnifiedAnime] {
        try await providerService.searchAnime(query: query, source: source, limit: limit)
    }

    func getAnimeDetails(id: String, source: AnimeSource) async throws -> UnifiedAnime {
        try await providerService.getAnimeDetails(id: id, source: source)
    }

    func aggregateSearch(query: String, limit: Int = 12) async -> AggregateSearchResult {
        await providerService.aggregateSearch(query: query, limit: limit)
    }

    func fetchMetadata(forMALIDs malIDs: [Int]) async -> AnimeMetadataFetchResult {
        await providerService.fetchMetadata(forMALIDs: malIDs)
    }

    func fetchAiringCalendar(forMALIDs malIDs: [Int]) async -> AiringCalendarResult {
        await providerService.fetchAiringCalendar(forMALIDs: malIDs)
    }

    func fetchSeason(year: Int, season: AnimeSeason) async throws -> [UnifiedAnime] {
        try await providerService.getSeasonAnime(year: year, season: season)
    }

    func fetchSeasonSchedule(year: Int, season: AnimeSeason) async throws -> [AnimeAiringEvent] {
        try await providerService.getSeasonSchedule(year: year, season: season)
    }

    func clearMemoryCache() async {
        await providerService.clearMemoryCache()
    }
}
