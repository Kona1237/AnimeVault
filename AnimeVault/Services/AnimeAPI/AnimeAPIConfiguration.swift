import Foundation

/// Configuration is read at launch from the process environment. In Xcode add the
/// variables under Scheme > Run > Arguments > Environment Variables. Do not ship a
/// client secret inside a distributed macOS binary.
struct AnimeAPIConfiguration: Sendable {
    let malClientID: String?
    let malClientSecret: String?
    let malRedirectURI: String?
    let aniListClientID: String?
    let aniListClientSecret: String?
    let kitsuClientID: String?
    let kitsuClientSecret: String?

    static func environment(_ values: [String: String] = ProcessInfo.processInfo.environment) -> AnimeAPIConfiguration {
        AnimeAPIConfiguration(
            malClientID: values["MAL_CLIENT_ID"].nonBlank,
            malClientSecret: values["MAL_CLIENT_SECRET"].nonBlank,
            malRedirectURI: values["MAL_REDIRECT_URI"].nonBlank,
            aniListClientID: values["ANILIST_CLIENT_ID"].nonBlank,
            aniListClientSecret: values["ANILIST_CLIENT_SECRET"].nonBlank,
            kitsuClientID: values["KITSU_CLIENT_ID"].nonBlank,
            kitsuClientSecret: values["KITSU_CLIENT_SECRET"].nonBlank
        )
    }
}

private extension Optional where Wrapped == String {
    var nonBlank: String? {
        guard let self else { return nil }
        let trimmed = self.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}
