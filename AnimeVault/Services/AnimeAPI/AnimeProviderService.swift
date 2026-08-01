import Foundation

struct AggregateSearchResult: Sendable {
    let anime: [UnifiedAnime]
    let failures: [AnimeSource: AnimeAPIError]
}

struct AnimeMetadataFetchResult: Sendable {
    let animeByMALID: [Int: UnifiedAnime]
    let unresolvedMALIDs: [Int]
    let failures: [AnimeSource: AnimeAPIError]
}

struct AnimeAiringEvent: Identifiable, Hashable, Sendable {
    let id: String
    let malID: Int
    let episode: Int
    let airingAt: Date
    let title: String
    let titleEnglish: String?
    let romajiTitle: String?
    let coverImageURL: String?

    init?(anime: UnifiedAnime) {
        guard let malID = anime.malID,
              let episode = anime.nextAiringEpisode,
              let airingAt = anime.nextAiringAt else { return nil }
        self.id = "\(malID)-\(episode)-\(Int(airingAt.timeIntervalSince1970))"
        self.malID = malID
        self.episode = episode
        self.airingAt = airingAt
        self.title = anime.title
        self.titleEnglish = anime.titleEnglish
        self.romajiTitle = anime.romajiTitle
        self.coverImageURL = anime.image
    }

    init(cache: CalendarAiringCache) {
        id = "\(cache.malID)-\(cache.episode)-\(Int(cache.airingAt.timeIntervalSince1970))"
        malID = cache.malID; episode = cache.episode; airingAt = cache.airingAt; title = cache.title
        titleEnglish = cache.titleEnglish; romajiTitle = cache.romajiTitle; coverImageURL = cache.coverImageURL
    }

    init(malID: Int, episode: Int, airingAt: Date, anime: UnifiedAnime) {
        id = "\(malID)-\(episode)-\(Int(airingAt.timeIntervalSince1970))"
        self.malID = malID; self.episode = episode; self.airingAt = airingAt; title = anime.title
        titleEnglish = anime.titleEnglish; romajiTitle = anime.romajiTitle; coverImageURL = anime.image
    }

    func title(for style: TitleDisplayStyle) -> String {
        switch style {
        case .english: return titleEnglish ?? romajiTitle ?? title
        case .romaji: return romajiTitle ?? titleEnglish ?? title
        }
    }
}

struct AiringCalendarResult: Sendable {
    let events: [AnimeAiringEvent]
    let error: AnimeAPIError?
}

enum AnimeSeason: String, CaseIterable, Sendable, Identifiable {
    case winter = "WINTER"
    case spring = "SPRING"
    case summer = "SUMMER"
    case fall = "FALL"
    var id: String { rawValue }
    var polishName: String {
        switch self { case .winter: "Zimowy"; case .spring: "Wiosenny"; case .summer: "Letni"; case .fall: "Jesienny" }
    }
    func dateInterval(year: Int) -> DateInterval {
        let startMonth: Int, endYear: Int, endMonth: Int
        switch self {
        case .winter: startMonth = 1; endYear = year; endMonth = 4
        case .spring: startMonth = 4; endYear = year; endMonth = 7
        case .summer: startMonth = 7; endYear = year; endMonth = 10
        case .fall: startMonth = 10; endYear = year + 1; endMonth = 1
        }
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return DateInterval(
            start: calendar.date(from: DateComponents(year: year, month: startMonth, day: 1))!,
            end: calendar.date(from: DateComponents(year: endYear, month: endMonth, day: 1))!
        )
    }
}

/// Registry/facade used by SwiftUI today and ready to back a future local HTTP API.
/// A failed provider is reported in `failures` and never discards useful results from
/// the remaining providers.
actor AnimeProviderService {
    static let shared = AnimeProviderService()

    private let client: AnimeHTTPClient
    private let providers: [AnimeSource: any AnimeProvider]
    private let aniListProvider: AniListProvider
    private let malIDFallbackProviders: [any MALIDAnimeProvider]

    init(configuration: AnimeAPIConfiguration = .environment(), client: AnimeHTTPClient = AnimeHTTPClient()) {
        self.client = client
        let malProvider = MALProvider(configuration: configuration, client: client)
        let aniListProvider = AniListProvider(client: client)
        let jikanProvider = JikanProvider(client: client)
        let kitsuProvider = KitsuProvider(client: client)
        self.aniListProvider = aniListProvider
        self.malIDFallbackProviders = [jikanProvider, malProvider]
        self.providers = [
            .mal: malProvider,
            .anilist: aniListProvider,
            .jikan: jikanProvider,
            .kitsu: kitsuProvider
        ]
    }

    /// Fetches from exactly one catalog source.
    func searchAnime(query: String, source: AnimeSource, limit: Int = 12) async throws -> [UnifiedAnime] {
        guard let provider = providers[source] else { throw AnimeAPIError.invalidConfiguration(source.rawValue) }
        return try await provider.searchAnime(query: query, limit: limit)
    }

    func getAnimeDetails(id: String, source: AnimeSource) async throws -> UnifiedAnime {
        guard let provider = providers[source] else { throw AnimeAPIError.invalidConfiguration(source.rawValue) }
        return try await provider.getAnimeDetails(id: id)
    }

    func getTrendingAnime(source: AnimeSource, limit: Int = 12) async throws -> [UnifiedAnime] {
        guard let provider = providers[source] else { throw AnimeAPIError.invalidConfiguration(source.rawValue) }
        return try await provider.getTrendingAnime(limit: limit)
    }

    func getSeasonAnime(year: Int, season: AnimeSeason) async throws -> [UnifiedAnime] {
        try await aniListProvider.getSeasonAnime(year: year, season: season)
    }

    func getSeasonSchedule(year: Int, season: AnimeSeason) async throws -> [AnimeAiringEvent] {
        let interval = season.dateInterval(year: year)
        return try await aniListProvider.getAiringSchedule(from: interval.start, to: interval.end)
    }

    /// Enriches MAL XML entries without changing their user-owned MAL fields. AniList
    /// handles the batch (including banner/tags); unresolved IDs fall back to Jikan
    /// and then the official MAL provider when it has a configured client ID.
    func fetchMetadata(forMALIDs malIDs: [Int]) async -> AnimeMetadataFetchResult {
        let requestedIDs = Array(Set(malIDs.filter { $0 > 0 })).sorted()
        guard !requestedIDs.isEmpty else {
            return AnimeMetadataFetchResult(animeByMALID: [:], unresolvedMALIDs: [], failures: [:])
        }

        var result: [Int: UnifiedAnime] = [:]
        var failures: [AnimeSource: AnimeAPIError] = [:]
        do {
            result = try await aniListProvider.getAnimeDetails(malIDs: requestedIDs)
        } catch let error as AnimeAPIError {
            failures[.anilist] = error
        } catch {
            failures[.anilist] = .transport(error.localizedDescription)
        }

        for malID in requestedIDs where result[malID] == nil {
            for provider in malIDFallbackProviders {
                do {
                    result[malID] = try await provider.getAnimeDetails(malID: malID)
                    break
                } catch let error as AnimeAPIError {
                    failures[provider.source] = error
                } catch {
                    failures[provider.source] = .transport(error.localizedDescription)
                }
            }
        }

        return AnimeMetadataFetchResult(
            animeByMALID: result,
            unresolvedMALIDs: requestedIDs.filter { result[$0] == nil },
            failures: failures
        )
    }

    /// AniList is used directly because it exposes an exact next episode number and
    /// Unix airing time publicly. A missing event is normal for completed or paused shows.
    func fetchAiringCalendar(forMALIDs malIDs: [Int]) async -> AiringCalendarResult {
        let requestedIDs = Array(Set(malIDs.filter { $0 > 0 })).sorted()
        guard !requestedIDs.isEmpty else { return AiringCalendarResult(events: [], error: nil) }
        var resolved: [Int: UnifiedAnime] = [:]
        var lastError: AnimeAPIError?
        for batch in requestedIDs.chunked(into: 8) {
            do {
                let values = try await aniListProvider.getAnimeDetails(malIDs: batch)
                resolved.merge(values) { current, _ in current }
            } catch let error as AnimeAPIError {
                lastError = error
            } catch {
                lastError = .transport(error.localizedDescription)
            }
        }
        let events = resolved.values.compactMap(AnimeAiringEvent.init).sorted { $0.airingAt < $1.airingAt }
        return AiringCalendarResult(events: events, error: events.isEmpty ? lastError : nil)
    }

    /// Concurrent multi-provider search. Results are emitted in the requested source
    /// priority and deduplicated by MAL ID when present, otherwise normalized title + year.
    func aggregateSearch(
        query: String,
        limit: Int = 12,
        sources: [AnimeSource] = [.anilist, .jikan, .kitsu]
    ) async -> AggregateSearchResult {
        let uniqueSources = sources.reduce(into: [AnimeSource]()) { result, source in
            if !result.contains(source) { result.append(source) }
        }
        let selected = uniqueSources.compactMap { source in providers[source].map { (source, $0) } }
        var responses: [AnimeSource: Result<[UnifiedAnime], AnimeAPIError>] = [:]

        await withTaskGroup(of: (AnimeSource, Result<[UnifiedAnime], AnimeAPIError>).self) { group in
            for (source, provider) in selected {
                group.addTask {
                    do {
                        return (source, .success(try await provider.searchAnime(query: query, limit: limit)))
                    } catch let error as AnimeAPIError {
                        return (source, .failure(error))
                    } catch {
                        return (source, .failure(.transport(error.localizedDescription)))
                    }
                }
            }
            for await (source, response) in group {
                responses[source] = response
            }
        }

        var failures: [AnimeSource: AnimeAPIError] = [:]
        var merged: [UnifiedAnime] = []
        var seen = Set<String>()
        for source in uniqueSources {
            guard let response = responses[source] else { continue }
            switch response {
            case .success(let values):
                for anime in values where seen.insert(deduplicationKey(for: anime)).inserted {
                    merged.append(anime)
                }
            case .failure(let error):
                failures[source] = error
            }
        }
        return AggregateSearchResult(anime: merged, failures: failures)
    }

    func clearMemoryCache() async {
        await client.removeAllCachedResponses()
    }

    private func deduplicationKey(for anime: UnifiedAnime) -> String {
        if let malID = anime.malID { return "mal:\(malID)" }
        let title = (anime.titleEnglish ?? anime.title)
            .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: .current)
            .components(separatedBy: CharacterSet.alphanumerics.inverted)
            .joined()
        let year = anime.year.map(String.init) ?? "unknown"
        return "title:\(title)|year:\(year)"
    }
}

private extension Array {
    func chunked(into size: Int) -> [[Element]] {
        guard size > 0 else { return [self] }
        return stride(from: 0, to: count, by: size).map { Array(self[$0..<Swift.min($0 + size, count)]) }
    }
}
