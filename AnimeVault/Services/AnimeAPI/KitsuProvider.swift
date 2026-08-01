import Foundation

/// Kitsu JSON:API adapter. Catalog reads are public; the configured Kitsu OAuth
/// values are reserved for future user actions and are not sent for these requests.
struct KitsuProvider: AnimeProvider {
    let source: AnimeSource = .kitsu
    private let client: AnimeHTTPClient

    init(client: AnimeHTTPClient) {
        self.client = client
    }

    func searchAnime(query: String, limit: Int) async throws -> [UnifiedAnime] {
        let query = try validatedQuery(query)
        let request = makeRequest(path: "/api/edge/anime", queryItems: [
            URLQueryItem(name: "filter[text]", value: query),
            URLQueryItem(name: "page[limit]", value: String(validatedLimit(limit))),
            URLQueryItem(name: "include", value: KitsuIncludes.catalog)
        ])
        do {
            let data = try await client.data(for: request)
            let document = try JSONDecoder.animeAPI.decode(KitsuListDocument.self, from: data)
            return document.data.map { KitsuMapper.map($0, included: document.included ?? []) }
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    func getAnimeDetails(id: String) async throws -> UnifiedAnime {
        guard !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw AnimeAPIError.invalidIdentifier(id) }
        let request = makeRequest(path: "/api/edge/anime/\(id)", queryItems: [
            URLQueryItem(name: "include", value: KitsuIncludes.details)
        ])
        do {
            let data = try await client.data(for: request, cacheTTL: 600)
            let document = try JSONDecoder.animeAPI.decode(KitsuSingleDocument.self, from: data)
            return KitsuMapper.map(document.data, included: document.included ?? [])
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    func getTrendingAnime(limit: Int) async throws -> [UnifiedAnime] {
        let request = makeRequest(path: "/api/edge/anime", queryItems: [
            URLQueryItem(name: "sort", value: "-userCount"),
            URLQueryItem(name: "page[limit]", value: String(validatedLimit(limit))),
            URLQueryItem(name: "include", value: KitsuIncludes.catalog)
        ])
        do {
            let data = try await client.data(for: request, cacheTTL: 300)
            let document = try JSONDecoder.animeAPI.decode(KitsuListDocument.self, from: data)
            return document.data.map { KitsuMapper.map($0, included: document.included ?? []) }
        } catch let error as AnimeAPIError {
            throw error
        } catch {
            throw AnimeAPIError.decoding(error.localizedDescription)
        }
    }

    private func makeRequest(path: String, queryItems: [URLQueryItem]) -> URLRequest {
        var components = URLComponents(string: "https://kitsu.io")!
        components.path = path
        components.queryItems = queryItems
        var request = URLRequest(url: components.url!)
        request.setValue("application/vnd.api+json", forHTTPHeaderField: "Accept")
        return request
    }
}

private enum KitsuIncludes {
    static let catalog = "mappings,genres,categories,animeProductions.producer"
    static let details = catalog
}

private struct KitsuListDocument: Decodable {
    let data: [KitsuResource]
    let included: [KitsuResource]?
}

private struct KitsuSingleDocument: Decodable {
    let data: KitsuResource
    let included: [KitsuResource]?
}

private struct KitsuResource: Decodable {
    struct Titles: Decodable {
        let en: String?
        let enJp: String?
        let jaJp: String?
        enum CodingKeys: String, CodingKey {
            case en
            case enJp = "en_jp"
            case jaJp = "ja_jp"
        }
    }

    struct Artwork: Decodable { let original: String?; let large: String? }

    struct Attributes: Decodable {
        let canonicalTitle: String?
        let titles: Titles?
        let synopsis: String?
        let description: String?
        let episodeCount: Int?
        let status: String?
        let averageRating: String?
        let posterImage: Artwork?
        let coverImage: Artwork?
        let startDate: String?
        let endDate: String?
        let subtype: String?
        let showType: String?
        let slug: String?
        let name: String?
        let canonicalName: String?
        let externalSite: String?
        let externalID: String?

        enum CodingKeys: String, CodingKey {
            case canonicalTitle, titles, synopsis, description, episodeCount, status, averageRating, posterImage, coverImage, startDate, endDate, subtype, showType, slug, name, canonicalName
            case externalSite = "externalSite"
            case externalID = "externalId"
        }
    }

    struct Reference: Decodable { let id: String; let type: String? }

    struct Relationship: Decodable {
        let references: [Reference]
        enum CodingKeys: String, CodingKey { case data }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            guard container.contains(.data), !(try container.decodeNil(forKey: .data)) else {
                references = []
                return
            }
            let nested = try container.superDecoder(forKey: .data)
            let value = try nested.singleValueContainer()
            if let array = try? value.decode([Reference].self) {
                references = array
            } else if let single = try? value.decode(Reference.self) {
                references = [single]
            } else {
                references = []
            }
        }
    }

    struct Relationships: Decodable {
        let mappings: Relationship?
        let genres: Relationship?
        let categories: Relationship?
        let animeProductions: Relationship?
        let producer: Relationship?

        enum CodingKeys: String, CodingKey {
            case mappings, genres, categories, producer
            case animeProductions = "animeProductions"
        }
    }

    let id: String
    let type: String
    let attributes: Attributes
    let relationships: Relationships?
}

private enum KitsuMapper {
    static func map(_ anime: KitsuResource, included: [KitsuResource]) -> UnifiedAnime {
        var byID: [String: KitsuResource] = [:]
        for resource in included {
            // JSON:API identity is type + id. Duplicate included resources are legal;
            // keep the first instead of trapping in Dictionary(uniqueKeysWithValues:).
            let key = resourceKey(type: resource.type, id: resource.id)
            if byID[key] == nil { byID[key] = resource }
        }
        let mappingResources = related(anime.relationships?.mappings, in: byID)
        let malID = mappingResources
            .first { ($0.attributes.externalSite ?? "").localizedCaseInsensitiveContains("myanimelist") }
            .flatMap { Int($0.attributes.externalID ?? "") }
        let genres = related(anime.relationships?.genres, in: byID).compactMap(resourceName)
        let themes = related(anime.relationships?.categories, in: byID).compactMap(resourceName)
        let productions = related(anime.relationships?.animeProductions, in: byID)
        let studios = productions
            .flatMap { related($0.relationships?.producer, in: byID) }
            .compactMap(resourceName)
        let title = anime.attributes.canonicalTitle
            ?? anime.attributes.titles?.enJp
            ?? anime.attributes.titles?.en
            ?? anime.attributes.titles?.jaJp
            ?? "Bez tytułu"
        let slug = anime.attributes.slug ?? anime.id
        return UnifiedAnime(
            id: anime.id,
            source: .kitsu,
            title: title,
            titleEnglish: anime.attributes.titles?.en,
            titleJapanese: anime.attributes.titles?.jaJp,
            synopsis: anime.attributes.synopsis ?? anime.attributes.description,
            episodes: anime.attributes.episodeCount,
            status: anime.attributes.status,
            score: anime.attributes.averageRating.flatMap(Double.init).flatMap { $0 > 0 ? $0 / 10 : nil },
            genres: genres,
            image: anime.attributes.posterImage?.large ?? anime.attributes.posterImage?.original,
            bannerImage: anime.attributes.coverImage?.large ?? anime.attributes.coverImage?.original,
            url: "https://kitsu.io/anime/\(slug)",
            startDate: anime.attributes.startDate,
            endDate: anime.attributes.endDate,
            studios: studios,
            malID: malID,
            romajiTitle: anime.attributes.titles?.enJp,
            mediaType: anime.attributes.showType ?? anime.attributes.subtype,
            themes: themes
        )
    }

    private static func related(_ relationship: KitsuResource.Relationship?, in byID: [String: KitsuResource]) -> [KitsuResource] {
        (relationship?.references ?? []).compactMap { reference in
            guard let type = reference.type else { return nil }
            return byID[resourceKey(type: type, id: reference.id)]
        }
    }

    private static func resourceKey(type: String, id: String) -> String { "\(type)#\(id)" }

    private static func resourceName(_ resource: KitsuResource) -> String? {
        resource.attributes.name ?? resource.attributes.canonicalName ?? resource.attributes.canonicalTitle ?? resource.attributes.slug
    }
}
