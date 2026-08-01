import Foundation

/// Stable source identifiers used by the integration layer and its public API.
/// Their raw values intentionally match the JSON contract: mal, anilist, jikan, kitsu.
enum AnimeSource: String, CaseIterable, Codable, Hashable, Sendable, Identifiable {
    case mal
    case anilist
    case jikan
    case kitsu

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .mal: "MyAnimeList"
        case .anilist: "AniList"
        case .jikan: "Jikan"
        case .kitsu: "Kitsu"
        }
    }
}

/// Provider-neutral response returned by every catalog adapter.
/// Optional properties are nil when the upstream API does not expose them.
struct UnifiedAnime: Identifiable, Codable, Hashable, Sendable {
    let id: String
    let source: AnimeSource
    let title: String
    let titleEnglish: String?
    let titleJapanese: String?
    let synopsis: String?
    let episodes: Int?
    let status: String?
    let score: Double?
    let genres: [String]
    let image: String?
    let bannerImage: String?
    let url: String?
    let startDate: String?
    let endDate: String?
    let studios: [String]
    let sourceMaterial: String?

    // Useful catalog fields retained by the app in addition to the shared contract.
    let malID: Int?
    let romajiTitle: String?
    let mediaType: String?
    let themes: [String]
    let year: Int?
    /// AniList's public live-airing information. Other providers leave these nil.
    let nextAiringEpisode: Int?
    let nextAiringAt: Date?

    init(
        id: String,
        source: AnimeSource,
        title: String,
        titleEnglish: String? = nil,
        titleJapanese: String? = nil,
        synopsis: String? = nil,
        episodes: Int? = nil,
        status: String? = nil,
        score: Double? = nil,
        genres: [String] = [],
        image: String? = nil,
        bannerImage: String? = nil,
        url: String? = nil,
        startDate: String? = nil,
        endDate: String? = nil,
        studios: [String] = [],
        sourceMaterial: String? = nil,
        malID: Int? = nil,
        romajiTitle: String? = nil,
        mediaType: String? = nil,
        themes: [String] = [],
        year: Int? = nil,
        nextAiringEpisode: Int? = nil,
        nextAiringAt: Date? = nil
    ) {
        self.id = id
        self.source = source
        self.title = title
        self.titleEnglish = titleEnglish.nilIfBlank
        self.titleJapanese = titleJapanese.nilIfBlank
        self.synopsis = synopsis.nilIfBlank
        self.episodes = episodes
        self.status = status.nilIfBlank
        self.score = score
        self.genres = genres.uniqueNonBlank
        self.image = image.nilIfBlank
        self.bannerImage = bannerImage.nilIfBlank
        self.url = url.nilIfBlank
        self.startDate = startDate.nilIfBlank
        self.endDate = endDate.nilIfBlank
        self.studios = studios.uniqueNonBlank
        self.sourceMaterial = sourceMaterial.nilIfBlank
        self.malID = malID
        self.romajiTitle = romajiTitle.nilIfBlank
        self.mediaType = mediaType.nilIfBlank
        self.themes = themes.uniqueNonBlank
        self.year = year ?? Self.year(in: startDate)
        self.nextAiringEpisode = nextAiringEpisode
        self.nextAiringAt = nextAiringAt
    }

    private static func year(in date: String?) -> Int? {
        guard let date, date.count >= 4 else { return nil }
        return Int(date.prefix(4))
    }
}

extension String {
    fileprivate var nilIfBlank: String? {
        let value = trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? nil : value
    }
}

extension Optional where Wrapped == String {
    fileprivate var nilIfBlank: String? {
        guard let self else { return nil }
        return self.nilIfBlank
    }
}

extension Array where Element == String {
    fileprivate var uniqueNonBlank: [String] {
        var seen = Set<String>()
        return compactMap { value in
            let normalized = value.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !normalized.isEmpty, seen.insert(normalized.localizedLowercase).inserted else { return nil }
            return normalized
        }
    }
}
