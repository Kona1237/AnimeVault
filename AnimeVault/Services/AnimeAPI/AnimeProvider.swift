import Foundation

protocol AnimeProvider: Sendable {
    var source: AnimeSource { get }
    func searchAnime(query: String, limit: Int) async throws -> [UnifiedAnime]
    func getAnimeDetails(id: String) async throws -> UnifiedAnime
    func getTrendingAnime(limit: Int) async throws -> [UnifiedAnime]
}

/// Implemented by catalog sources that can resolve a MyAnimeList ID directly.
/// It lets MAL XML imports enrich metadata without relying on title matching.
protocol MALIDAnimeProvider: AnimeProvider {
    func getAnimeDetails(malID: Int) async throws -> UnifiedAnime
}

extension AnimeProvider {
    func validatedLimit(_ limit: Int) -> Int {
        min(max(limit, 1), 50)
    }

    func validatedQuery(_ query: String) throws -> String {
        let cleaned = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { throw AnimeAPIError.noResults }
        return cleaned
    }
}
