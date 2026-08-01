import Foundation

/// Official MyAnimeList REST v2 adapter. Public catalog reads use only the client ID;
/// OAuth access tokens are deliberately kept in MALOAuthPKCE for future user features.
struct MALProvider: MALIDAnimeProvider {
    let source: AnimeSource = .mal
    private let configuration: AnimeAPIConfiguration
    private let client: AnimeHTTPClient

    init(configuration: AnimeAPIConfiguration, client: AnimeHTTPClient) {
        self.configuration = configuration
        self.client = client
    }

    func searchAnime(query: String, limit: Int) async throws -> [UnifiedAnime] {
        let query = try validatedQuery(query)
        let request = try makeRequest(
            path: "/v2/anime",
            queryItems: [
                URLQueryItem(name: "q", value: query),
                URLQueryItem(name: "limit", value: String(validatedLimit(limit))),
                URLQueryItem(name: "fields", value: MALFields.summary)
            ]
        )
        do {
            let data = try await client.data(for: request)
            return try JSONDecoder.animeAPI.decode(MALListResponse.self, from: data).data.map { MALMapper.map($0.node) }
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    func getAnimeDetails(id: String) async throws -> UnifiedAnime {
        guard let numericID = Int(id), numericID > 0 else { throw AnimeAPIError.invalidIdentifier(id) }
        let request = try makeRequest(
            path: "/v2/anime/\(numericID)",
            queryItems: [URLQueryItem(name: "fields", value: MALFields.details)]
        )
        do {
            let data = try await client.data(for: request, cacheTTL: 600)
            return MALMapper.map(try JSONDecoder.animeAPI.decode(MALNode.self, from: data))
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    func getAnimeDetails(malID: Int) async throws -> UnifiedAnime {
        try await getAnimeDetails(id: String(malID))
    }

    func getTrendingAnime(limit: Int) async throws -> [UnifiedAnime] {
        let request = try makeRequest(
            path: "/v2/anime/ranking",
            queryItems: [
                URLQueryItem(name: "ranking_type", value: "airing"),
                URLQueryItem(name: "limit", value: String(validatedLimit(limit))),
                URLQueryItem(name: "fields", value: MALFields.summary)
            ]
        )
        do {
            let data = try await client.data(for: request, cacheTTL: 300)
            return try JSONDecoder.animeAPI.decode(MALListResponse.self, from: data).data.map { MALMapper.map($0.node) }
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    private func makeRequest(path: String, queryItems: [URLQueryItem]) throws -> URLRequest {
        guard let clientID = configuration.malClientID else {
            throw AnimeAPIError.invalidConfiguration("ustaw MAL_CLIENT_ID dla official MyAnimeList API")
        }
        var components = URLComponents(string: "https://api.myanimelist.net")!
        components.path = path
        components.queryItems = queryItems
        guard let url = components.url else { throw AnimeAPIError.invalidResponse(statusCode: 0) }
        var request = URLRequest(url: url)
        request.setValue(clientID, forHTTPHeaderField: "X-MAL-CLIENT-ID")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        return request
    }
}

private enum MALFields {
    static let summary = "id,title,main_picture,alternative_titles,start_date,end_date,synopsis,mean,media_type,status,genres,num_episodes,start_season,source,studios"
    static let details = "id,title,main_picture,alternative_titles,start_date,end_date,synopsis,mean,media_type,status,genres,num_episodes,start_season,source,studios,background,average_episode_duration,rating"
}

private struct MALListResponse: Decodable {
    struct Item: Decodable { let node: MALNode }
    let data: [Item]
}

private struct MALNode: Decodable {
    struct Picture: Decodable { let medium: String?; let large: String? }
    struct AlternativeTitles: Decodable { let en: String?; let ja: String?; let synonyms: [String]? }
    struct Named: Decodable { let id: Int?; let name: String }
    struct StartSeason: Decodable { let year: Int?; let season: String? }

    let id: Int
    let title: String
    let mainPicture: Picture?
    let alternativeTitles: AlternativeTitles?
    let startDate: String?
    let endDate: String?
    let synopsis: String?
    let mean: Double?
    let mediaType: String?
    let status: String?
    let genres: [Named]?
    let numEpisodes: Int?
    let startSeason: StartSeason?
    let source: String?
    let studios: [Named]?
}

private enum MALMapper {
    static func map(_ node: MALNode) -> UnifiedAnime {
        UnifiedAnime(
            id: String(node.id),
            source: .mal,
            title: node.title,
            titleEnglish: node.alternativeTitles?.en,
            titleJapanese: node.alternativeTitles?.ja,
            synopsis: node.synopsis,
            episodes: node.numEpisodes,
            status: node.status,
            score: node.mean,
            genres: node.genres?.map(\.name) ?? [],
            image: node.mainPicture?.large ?? node.mainPicture?.medium,
            url: "https://myanimelist.net/anime/\(node.id)",
            startDate: node.startDate,
            endDate: node.endDate,
            studios: node.studios?.map(\.name) ?? [],
            sourceMaterial: node.source,
            malID: node.id,
            romajiTitle: node.title,
            mediaType: node.mediaType,
            year: node.startSeason?.year
        )
    }
}
