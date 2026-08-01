import Foundation
import Security
import AuthenticationServices
import AppKit

struct MALCredentials: Codable, Sendable, Equatable {
    var clientID: String
    var clientSecret: String
    var redirectURI: String

    var isComplete: Bool {
        !clientID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        !redirectURI.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

struct MALStoredToken: Codable, Sendable {
    let accessToken: String
    let refreshToken: String
    let expiresAt: Date
    let tokenType: String

    var needsRefresh: Bool { expiresAt.timeIntervalSinceNow < 120 }
}

enum MALSecurityError: LocalizedError {
    case keychain(OSStatus)
    case missingCredentials
    case missingToken
    case invalidCallback
    case stateMismatch
    case tokenExchange(String)
    case cancelled

    var errorDescription: String? {
        switch self {
        case .keychain(let status): "Błąd macOS Keychain: \(status)"
        case .missingCredentials: "Najpierw zapisz MAL Client ID i redirect URI."
        case .missingToken: "Konto MAL nie jest połączone."
        case .invalidCallback: "MAL zwrócił nieprawidłowy adres callback."
        case .stateMismatch: "Odrzucono callback MAL: parametr state nie pasuje."
        case .tokenExchange(let message): "Nie udało się uzyskać tokenu MAL: \(message)"
        case .cancelled: "Logowanie MAL zostało anulowane."
        }
    }
}

enum MALSecureStore {
    private static let service = "com.example.AnimeVault.MyAnimeList"
    private static let credentialsAccount = "credentials"
    private static let tokenAccount = "oauth-token"

    static func saveCredentials(_ value: MALCredentials) throws {
        try save(try JSONEncoder().encode(value), account: credentialsAccount)
    }

    static func loadCredentials() throws -> MALCredentials? {
        guard let data = try load(account: credentialsAccount) else { return nil }
        return try JSONDecoder().decode(MALCredentials.self, from: data)
    }

    static func saveToken(_ value: MALStoredToken) throws {
        try save(try JSONEncoder().encode(value), account: tokenAccount)
    }

    static func loadToken() throws -> MALStoredToken? {
        guard let data = try load(account: tokenAccount) else { return nil }
        return try JSONDecoder().decode(MALStoredToken.self, from: data)
    }

    static func deleteToken() throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: tokenAccount
        ]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw MALSecurityError.keychain(status)
        }
    }

    private static func save(_ data: Data, account: String) throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        let update = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if update == errSecItemNotFound {
            var insertion = query
            attributes.forEach { insertion[$0.key] = $0.value }
            let status = SecItemAdd(insertion as CFDictionary, nil)
            guard status == errSecSuccess else { throw MALSecurityError.keychain(status) }
        } else if update != errSecSuccess {
            throw MALSecurityError.keychain(update)
        }
    }

    private static func load(account: String) throws -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = item as? Data else {
            throw MALSecurityError.keychain(status)
        }
        return data
    }
}

private struct MALTokenResponse: Decodable {
    let accessToken: String
    let refreshToken: String
    let expiresIn: Int
    let tokenType: String
}

enum MALTokenExchange {
    static func requestToken(
        credentials: MALCredentials,
        authorizationCode: String,
        codeVerifier: String
    ) async throws -> MALStoredToken {
        var values = [
            URLQueryItem(name: "client_id", value: credentials.clientID),
            URLQueryItem(name: "grant_type", value: "authorization_code"),
            URLQueryItem(name: "code", value: authorizationCode),
            URLQueryItem(name: "redirect_uri", value: credentials.redirectURI),
            URLQueryItem(name: "code_verifier", value: codeVerifier)
        ]
        if !credentials.clientSecret.isEmpty {
            values.append(URLQueryItem(name: "client_secret", value: credentials.clientSecret))
        }
        return try await perform(values: values)
    }

    static func refresh(credentials: MALCredentials, refreshToken: String) async throws -> MALStoredToken {
        var values = [
            URLQueryItem(name: "client_id", value: credentials.clientID),
            URLQueryItem(name: "grant_type", value: "refresh_token"),
            URLQueryItem(name: "refresh_token", value: refreshToken)
        ]
        if !credentials.clientSecret.isEmpty {
            values.append(URLQueryItem(name: "client_secret", value: credentials.clientSecret))
        }
        return try await perform(values: values)
    }

    private static func perform(values: [URLQueryItem]) async throws -> MALStoredToken {
        var form = URLComponents()
        form.queryItems = values
        var request = URLRequest(url: URL(string: "https://myanimelist.net/v1/oauth2/token")!)
        request.httpMethod = "POST"
        request.timeoutInterval = 30
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = form.percentEncodedQuery?.data(using: .utf8)
        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let message = String(data: data, encoding: .utf8) ?? "nieznana odpowiedź"
            throw MALSecurityError.tokenExchange(message)
        }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let value = try decoder.decode(MALTokenResponse.self, from: data)
        let token = MALStoredToken(
            accessToken: value.accessToken,
            refreshToken: value.refreshToken,
            expiresAt: Date().addingTimeInterval(TimeInterval(value.expiresIn)),
            tokenType: value.tokenType
        )
        try MALSecureStore.saveToken(token)
        return token
    }
}

actor MALTokenManager {
    static let shared = MALTokenManager()

    func validAccessToken(forceRefresh: Bool = false) async throws -> String {
        guard let credentials = try MALSecureStore.loadCredentials(), credentials.isComplete else {
            throw MALSecurityError.missingCredentials
        }
        guard let token = try MALSecureStore.loadToken() else { throw MALSecurityError.missingToken }
        if !forceRefresh, !token.needsRefresh { return token.accessToken }
        return try await MALTokenExchange.refresh(
            credentials: credentials,
            refreshToken: token.refreshToken
        ).accessToken
    }
}

@MainActor
final class MALOAuthCoordinator: NSObject, ObservableObject, ASWebAuthenticationPresentationContextProviding {
    private var session: ASWebAuthenticationSession?

    func signIn() async throws {
        guard let credentials = try MALSecureStore.loadCredentials(), credentials.isComplete else {
            throw MALSecurityError.missingCredentials
        }
        guard let callbackScheme = URL(string: credentials.redirectURI)?.scheme else {
            throw MALSecurityError.invalidCallback
        }
        let state = Self.randomValue(length: 48)
        let verifier = MALOAuthPKCE.makeCodeVerifier()
        var components = URLComponents(string: "https://myanimelist.net/v1/oauth2/authorize")!
        components.queryItems = [
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "client_id", value: credentials.clientID),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "redirect_uri", value: credentials.redirectURI),
            URLQueryItem(name: "code_challenge", value: verifier),
            URLQueryItem(name: "code_challenge_method", value: "plain")
        ]
        guard let authorizationURL = components.url else { throw MALSecurityError.invalidCallback }

        let callbackURL: URL = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<URL, Error>) in
            let session = ASWebAuthenticationSession(url: authorizationURL, callbackURLScheme: callbackScheme) { url, error in
                if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin {
                    continuation.resume(throwing: MALSecurityError.cancelled)
                } else if let error {
                    continuation.resume(throwing: error)
                } else if let url {
                    continuation.resume(returning: url)
                } else {
                    continuation.resume(throwing: MALSecurityError.invalidCallback)
                }
            }
            session.presentationContextProvider = self
            session.prefersEphemeralWebBrowserSession = false
            self.session = session
            guard session.start() else {
                continuation.resume(throwing: MALSecurityError.invalidCallback)
                return
            }
        }
        session = nil
        let callback = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false)
        let returnedState = callback?.queryItems?.first(where: { $0.name == "state" })?.value
        guard returnedState == state else { throw MALSecurityError.stateMismatch }
        guard let code = callback?.queryItems?.first(where: { $0.name == "code" })?.value else {
            throw MALSecurityError.invalidCallback
        }
        _ = try await MALTokenExchange.requestToken(
            credentials: credentials,
            authorizationCode: code,
            codeVerifier: verifier
        )
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        NSApplication.shared.keyWindow ?? NSApplication.shared.windows.first ?? ASPresentationAnchor()
    }

    private static func randomValue(length: Int) -> String {
        let allowed = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        var bytes = [UInt8](repeating: 0, count: length)
        if SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess {
            return String(bytes.map { allowed[Int($0) % allowed.count] })
        }
        return UUID().uuidString + UUID().uuidString
    }
}
