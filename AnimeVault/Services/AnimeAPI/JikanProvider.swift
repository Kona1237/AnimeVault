import Foundation

/// Read-only, unofficial MyAnimeList-compatible catalog adapter.
struct JikanProvider: MALIDAnimeProvider {
    let source: AnimeSource = .jikan
    private let client: AnimeHTTPClient

    init(client: AnimeHTTPClient) {
        self.client = client
    }

    func searchAnime(query: String, limit: Int) async throws -> [UnifiedAnime] {
        let query = try validatedQuery(query)
        let request = makeRequest(path: "/v4/anime", queryItems: [
            URLQueryItem(name: "q", value: query),
            URLQueryItem(name: "limit", value: String(validatedLimit(limit))),
            URLQueryItem(name: "sfw", value: "true")
        ])
        return try await decodeList(request)
    }

    func getAnimeDetails(id: String) async throws -> UnifiedAnime {
        guard let numericID = Int(id), numericID > 0 else { throw AnimeAPIError.invalidIdentifier(id) }
        let request = makeRequest(path: "/v4/anime/\(numericID)/full")
        do {
            let data = try await client.data(for: request, cacheTTL: 600)
            return JikanMapper.map(try JSONDecoder().decode(JikanSingleResponse.self, from: data).data)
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
        let request = makeRequest(path: "/v4/top/anime", queryItems: [
            URLQueryItem(name: "filter", value: "airing"),
            URLQueryItem(name: "limit", value: String(validatedLimit(limit)))
        ])
        return try await decodeList(request, cacheTTL: 300)
    }

    private func decodeList(_ request: URLRequest, cacheTTL: TimeInterval = 120) async throws -> [UnifiedAnime] {
        do {
            let data = try await client.data(for: request, cacheTTL: cacheTTL)
            return try JSONDecoder().decode(JikanListResponse.self, from: data).data.map(JikanMapper.map)
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    private func makeRequest(path: String, queryItems: [URLQueryItem] = []) -> URLRequest {
        var components = URLComponents(string: "https://api.jikan.moe")!
        components.path = path
        components.queryItems = queryItems.isEmpty ? nil : queryItems
        return URLRequest(url: components.url!)
    }
}

private struct JikanListResponse: Decodable { let data: [JikanAnime] }
private struct JikanSingleResponse: Decodable { let data: JikanAnime }

private struct JikanAnime: Decodable {
    struct Named: Decodable { let name: String }
    struct Aired: Decodable { let from: String?; let to: String? }
    struct Images: Decodable {
        struct ImageSet: Decodable {
            let imageURL: String?
            let largeImageURL: String?
            enum CodingKeys: String, CodingKey {
                case imageURL = "image_url"
                case largeImageURL = "large_image_url"
            }
        }
        let jpg: ImageSet?
        let webp: ImageSet?
    }

    let malID: Int
    let url: String?
    let title: String?
    let titleEnglish: String?
    let titleJapanese: String?
    let synopsis: String?
    let episodes: Int?
    let status: String?
    let score: Double?
    let genres: [Named]
    let explicitGenres: [Named]
    let themes: [Named]
    let demographics: [Named]
    let images: Images
    let aired: Aired?
    let studios: [Named]
    let source: String?
    let year: Int?
    let type: String?

    enum CodingKeys: String, CodingKey {
        case malID = "mal_id"
        case url, title, synopsis, episodes, status, score, genres, themes, demographics, images, aired, studios, source, year, type
        case titleEnglish = "title_english"
        case titleJapanese = "title_japanese"
        case explicitGenres = "explicit_genres"
    }
}

private enum JikanMapper {
    static func map(_ anime: JikanAnime) -> UnifiedAnime {
        let image = anime.images.jpg?.largeImageURL
            ?? anime.images.webp?.largeImageURL
            ?? anime.images.jpg?.imageURL
            ?? anime.images.webp?.imageURL
        let startDate = datePart(anime.aired?.from)
        return UnifiedAnime(
            id: String(anime.malID),
            source: .jikan,
            title: anime.titleEnglish ?? anime.title ?? anime.titleJapanese ?? "Bez tytułu",
            titleEnglish: anime.titleEnglish,
            titleJapanese: anime.titleJapanese,
            synopsis: anime.synopsis,
            episodes: anime.episodes,
            status: anime.status,
            score: anime.score.flatMap { $0 > 0 ? $0 : nil },
            genres: (anime.genres + anime.explicitGenres).map(\.name),
            image: image,
            url: anime.url,
            startDate: startDate,
            endDate: datePart(anime.aired?.to),
            studios: anime.studios.map(\.name),
            sourceMaterial: anime.source,
            malID: anime.malID,
            romajiTitle: anime.title,
            mediaType: anime.type,
            themes: (anime.themes + anime.demographics).map(\.name),
            year: anime.year
        )
    }

    private static func datePart(_ value: String?) -> String? {
        guard let value, value.count >= 10 else { return nil }
        return String(value.prefix(10))
    }
}
