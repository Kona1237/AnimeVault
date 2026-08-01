import Foundation
import Security

/// OAuth 2.0 + PKCE request builder for future MyAnimeList user-list features.
/// It does not persist a token and it never silently authenticates catalog requests.
struct MALOAuthPKCE: Sendable {
    private let configuration: AnimeAPIConfiguration

    init(configuration: AnimeAPIConfiguration = .environment()) {
        self.configuration = configuration
    }

    func makeAuthorizationURL(state: String, codeVerifier: String) throws -> URL {
        guard let clientID = configuration.malClientID, let redirectURI = configuration.malRedirectURI else {
            throw AnimeAPIError.invalidConfiguration("MAL_CLIENT_ID i MAL_REDIRECT_URI są wymagane dla OAuth2 MAL")
        }
        guard (43...128).contains(codeVerifier.count) else {
            throw AnimeAPIError.invalidConfiguration("PKCE code verifier musi mieć 43–128 znaków")
        }
        var components = URLComponents(string: "https://myanimelist.net/v1/oauth2/authorize")!
        // MAL accepts the verifier itself as code_challenge (plain PKCE flow).
        components.queryItems = [
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "client_id", value: clientID),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "code_challenge", value: codeVerifier),
            URLQueryItem(name: "state", value: state)
        ]
        guard let url = components.url else { throw AnimeAPIError.invalidResponse(statusCode: 0) }
        return url
    }

    func makeTokenRequest(authorizationCode: String, codeVerifier: String) throws -> URLRequest {
        guard let clientID = configuration.malClientID, let redirectURI = configuration.malRedirectURI else {
            throw AnimeAPIError.invalidConfiguration("MAL_CLIENT_ID i MAL_REDIRECT_URI są wymagane dla OAuth2 MAL")
        }
        var form = URLComponents()
        var values = [
            URLQueryItem(name: "client_id", value: clientID),
            URLQueryItem(name: "grant_type", value: "authorization_code"),
            URLQueryItem(name: "code", value: authorizationCode),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "code_verifier", value: codeVerifier)
        ]
        if let secret = configuration.malClientSecret {
            values.append(URLQueryItem(name: "client_secret", value: secret))
        }
        form.queryItems = values
        var request = URLRequest(url: URL(string: "https://myanimelist.net/v1/oauth2/token")!)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = form.percentEncodedQuery?.data(using: .utf8)
        return request
    }

    static func makeCodeVerifier() -> String {
        let allowed = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        var bytes = [UInt8](repeating: 0, count: 64)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        guard status == errSecSuccess else {
            return UUID().uuidString.replacingOccurrences(of: "-", with: "")
                + UUID().uuidString.replacingOccurrences(of: "-", with: "")
        }
        return String(bytes.map { allowed[Int($0) % allowed.count] })
    }
}

struct MALOAuthToken: Decodable, Sendable {
    let accessToken: String
    let refreshToken: String?
    let expiresIn: Int
    let tokenType: String
}
