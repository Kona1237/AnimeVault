import Foundation

/// AniList GraphQL catalog adapter. Its read-only queries are intentionally made
/// without credentials; OAuth is only needed when user-owned AniList data is added.
struct AniListProvider: MALIDAnimeProvider {
    let source: AnimeSource = .anilist
    private let client: AnimeHTTPClient

    init(client: AnimeHTTPClient) {
        self.client = client
    }

    func searchAnime(query: String, limit: Int) async throws -> [UnifiedAnime] {
        let value = try validatedQuery(query)
        let payload: AniListPagePayload = try await perform(
            query: AniListQuery.search,
            variables: ["search": value, "limit": validatedLimit(limit)]
        )
        return payload.page.media.map(AniListMapper.map)
    }

    func getAnimeDetails(id: String) async throws -> UnifiedAnime {
        guard let numericID = Int(id), numericID > 0 else { throw AnimeAPIError.invalidIdentifier(id) }
        let payload: AniListMediaPayload = try await perform(
            query: AniListQuery.details,
            variables: ["id": numericID],
            cacheTTL: 600
        )
        guard let media = payload.media else { throw AnimeAPIError.notFound }
        return AniListMapper.map(media)
    }

    func getAnimeDetails(malID: Int) async throws -> UnifiedAnime {
        guard let anime = try await getAnimeDetails(malIDs: [malID])[malID] else {
            throw AnimeAPIError.notFound
        }
        return anime
    }

    /// Uses GraphQL aliases to fetch up to twenty MAL-linked entries in one request.
    /// This keeps a large MAL XML import below AniList's request-rate limits.
    func getAnimeDetails(malIDs: [Int]) async throws -> [Int: UnifiedAnime] {
        let uniqueIDs = Array(Set(malIDs.filter { $0 > 0 })).sorted()
        guard !uniqueIDs.isEmpty else { return [:] }
        var resolved: [Int: UnifiedAnime] = [:]
        for batch in uniqueIDs.chunked(into: 20) {
            let payload: [String: AniListMedia?] = try await perform(
                query: AniListQuery.detailsByMALIDs(batch),
                variables: [:],
                cacheTTL: 600
            )
            for (index, malID) in batch.enumerated() {
                if let media = payload["mal_\(index)"] ?? nil {
                    resolved[malID] = AniListMapper.map(media)
                }
            }
        }
        return resolved
    }

    func getTrendingAnime(limit: Int) async throws -> [UnifiedAnime] {
        let payload: AniListPagePayload = try await perform(
            query: AniListQuery.trending,
            variables: ["limit": validatedLimit(limit)],
            cacheTTL: 300
        )
        return payload.page.media.map(AniListMapper.map)
    }

    func getSeasonAnime(year: Int, season: AnimeSeason, page: Int = 1, limit: Int = 50) async throws -> [UnifiedAnime] {
        var currentPage = max(1, page)
        let pageSize = min(max(limit, 1), 50)
        var anime: [UnifiedAnime] = []
        repeat {
            let payload: AniListPagePayload = try await perform(
                query: AniListQuery.season,
                variables: ["year": year, "season": season.rawValue, "page": currentPage, "limit": pageSize],
                cacheTTL: 900
            )
            anime.append(contentsOf: payload.page.media.map(AniListMapper.map))
            guard payload.page.pageInfo?.hasNextPage == true else { break }
            currentPage += 1
        } while currentPage <= 20
        return anime
    }

    func getAiringSchedule(from start: Date, to end: Date) async throws -> [AnimeAiringEvent] {
        var page = 1
        var events: [AnimeAiringEvent] = []
        while true {
            let payload: AniListSchedulePayload = try await perform(
                query: AniListQuery.airingSchedule,
                variables: ["start": Int(start.timeIntervalSince1970), "end": Int(end.timeIntervalSince1970), "page": page],
                cacheTTL: 900
            )
            for item in payload.page.airingSchedules {
                let anime = AniListMapper.map(item.media)
                if let malID = anime.malID {
                    events.append(AnimeAiringEvent(malID: malID, episode: item.episode, airingAt: Date(timeIntervalSince1970: TimeInterval(item.airingAt)), anime: anime))
                }
            }
            guard payload.page.pageInfo.hasNextPage, page < 100 else { break }
            page += 1
        }
        return events.sorted { $0.airingAt < $1.airingAt }
    }

    private func perform<Payload: Decodable>(
        query: String,
        variables: [String: Any],
        cacheTTL: TimeInterval = 120
    ) async throws -> Payload {
        var request = URLRequest(url: URL(string: "https://graphql.anilist.co")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["query": query, "variables": variables])
        do {
            let data = try await client.data(for: request, cacheTTL: cacheTTL, cacheable: true)
            let response = try JSONDecoder.animeAPI.decode(AniListEnvelope<Payload>.self, from: data)
            if let message = response.errors?.first?.message { throw AnimeAPIError.invalidResponse(statusCode: 200).withMessage(message) }
            guard let payload = response.data else { throw AnimeAPIError.invalidResponse(statusCode: 200) }
            return payload
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }
}

private extension AnimeAPIError {
    func withMessage(_ message: String) -> AnimeAPIError {
        switch self {
        case .invalidResponse(let statusCode): .decoding("GraphQL \(statusCode): \(message)")
        default: self
        }
    }
}

private enum AniListQuery {
    static let mediaFields = """
      id idMal format status episodes averageScore source siteUrl seasonYear
      title { romaji english native }
      description(asHtml: false)
      genres
      tags { name category }
      coverImage { large }
      bannerImage
      startDate { year month day }
      endDate { year month day }
      studios { nodes { name } }
      nextAiringEpisode { airingAt episode }
    """

    static let search = """
    query ($search: String, $limit: Int) {
      Page(perPage: $limit) { media(search: $search, type: ANIME) { \(mediaFields) } }
    }
    """

    static let details = """
    query ($id: Int) { Media(id: $id, type: ANIME) { \(mediaFields) } }
    """

    static func detailsByMALIDs(_ ids: [Int]) -> String {
        let aliases = ids.enumerated().map { index, id in
            "mal_\(index): Media(idMal: \(id), type: ANIME) { \(mediaFields) }"
        }.joined(separator: "\n")
        return "query { \(aliases) }"
    }

    static let trending = """
    query ($limit: Int) {
      Page(perPage: $limit) { media(type: ANIME, sort: TRENDING_DESC) { \(mediaFields) } }
    }
    """

    static let season = """
    query ($year: Int, $season: MediaSeason, $page: Int, $limit: Int) {
      Page(page: $page, perPage: $limit) {
        pageInfo { hasNextPage }
        media(type: ANIME, seasonYear: $year, season: $season, sort: POPULARITY_DESC) { \(mediaFields) }
      }
    }
    """

    static let airingSchedule = """
    query ($start: Int, $end: Int, $page: Int) {
      Page(page: $page, perPage: 50) {
        pageInfo { hasNextPage }
        airingSchedules(sort: TIME, airingAt_greater: $start, airingAt_lesser: $end) {
          airingAt episode media { id idMal title { romaji english native } coverImage { large } }
        }
      }
    }
    """
}

private extension Array {
    func chunked(into size: Int) -> [[Element]] {
        guard size > 0 else { return [self] }
        return stride(from: 0, to: count, by: size).map {
            Array(self[$0..<Swift.min($0 + size, count)])
        }
    }
}

private struct AniListEnvelope<Payload: Decodable>: Decodable {
    struct GraphQLError: Decodable { let message: String }
    let data: Payload?
    let errors: [GraphQLError]?
}

private struct AniListPagePayload: Decodable {
    struct Page: Decodable {
        struct PageInfo: Decodable { let hasNextPage: Bool }
        let media: [AniListMedia]
        let pageInfo: PageInfo?
    }
    let page: Page
    enum CodingKeys: String, CodingKey { case page = "Page" }
}

private struct AniListMediaPayload: Decodable {
    let media: AniListMedia?
    enum CodingKeys: String, CodingKey { case media = "Media" }
}

private struct AniListSchedulePayload: Decodable {
    struct Page: Decodable {
        struct PageInfo: Decodable { let hasNextPage: Bool }
        struct Schedule: Decodable { let airingAt: Int; let episode: Int; let media: AniListMedia }
        let pageInfo: PageInfo
        let airingSchedules: [Schedule]
    }
    let page: Page
    enum CodingKeys: String, CodingKey { case page = "Page" }
}

private struct AniListMedia: Decodable {
    struct Titles: Decodable { let romaji: String?; let english: String?; let native: String? }
    struct Tag: Decodable { let name: String; let category: String? }
    struct Image: Decodable { let large: String? }
    struct Studios: Decodable { struct Node: Decodable { let name: String }; let nodes: [Node] }
    struct Airing: Decodable { let airingAt: Int; let episode: Int }
    struct FuzzyDate: Decodable {
        let year: Int?
        let month: Int?
        let day: Int?

        var isoValue: String? {
            guard let year, year > 0 else { return nil }
            guard let month, let day, month > 0, day > 0 else { return String(year) }
            return String(format: "%04d-%02d-%02d", year, month, day)
        }
    }

    let id: Int
    let idMal: Int?
    let title: Titles
    let format: String?
    let status: String?
    let episodes: Int?
    let averageScore: Double?
    let source: String?
    let siteUrl: String?
    let seasonYear: Int?
    let description: String?
    let genres: [String]?
    let tags: [Tag]?
    let coverImage: Image?
    let bannerImage: String?
    let startDate: FuzzyDate?
    let endDate: FuzzyDate?
    let studios: Studios?
    let nextAiringEpisode: Airing?
}

private enum AniListMapper {
    static func map(_ media: AniListMedia) -> UnifiedAnime {
        let title = media.title.english ?? media.title.romaji ?? media.title.native ?? "Bez tytułu"
        return UnifiedAnime(
            id: String(media.id),
            source: .anilist,
            title: title,
            titleEnglish: media.title.english,
            titleJapanese: media.title.native,
            synopsis: media.description,
            episodes: media.episodes,
            status: media.status,
            score: media.averageScore.flatMap { $0 > 0 ? $0 / 10 : nil },
            genres: media.genres ?? [],
            image: media.coverImage?.large,
            bannerImage: media.bannerImage,
            url: media.siteUrl,
            startDate: media.startDate?.isoValue,
            endDate: media.endDate?.isoValue,
            studios: media.studios?.nodes.map(\.name) ?? [],
            sourceMaterial: media.source,
            malID: media.idMal,
            romajiTitle: media.title.romaji,
            mediaType: media.format,
            themes: (media.tags ?? []).filter { $0.category == "Theme" }.map(\.name),
            year: media.seasonYear,
            nextAiringEpisode: media.nextAiringEpisode?.episode,
            nextAiringAt: media.nextAiringEpisode.map { Date(timeIntervalSince1970: TimeInterval($0.airingAt)) }
        )
    }
}
