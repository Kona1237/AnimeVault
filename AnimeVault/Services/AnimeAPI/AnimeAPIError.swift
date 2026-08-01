import Foundation

enum AnimeAPIError: Error, LocalizedError, Sendable, Equatable {
    case invalidConfiguration(String)
    case invalidIdentifier(String)
    case timeout
    case rateLimited(retryAfter: TimeInterval?)
    case notFound
    case unauthorized
    case serverUnavailable(statusCode: Int)
    case invalidResponse(statusCode: Int)
    case decoding(String)
    case transport(String)
    case noResults

    var errorDescription: String? {
        switch self {
        case .invalidConfiguration(let message): "Brak konfiguracji API: \(message)"
        case .invalidIdentifier(let value): "Nieprawidłowy identyfikator anime: \(value)"
        case .timeout: "Przekroczono czas oczekiwania na odpowiedź API."
        case .rateLimited: "API ograniczyło liczbę zapytań. Spróbuj ponownie za chwilę."
        case .notFound: "Nie znaleziono anime."
        case .unauthorized: "Brak lub nieprawidłowy token API."
        case .serverUnavailable: "Usługa API jest chwilowo niedostępna."
        case .invalidResponse(let statusCode): "API zwróciło nieoczekiwaną odpowiedź HTTP \(statusCode)."
        case .decoding(let message): "Nie udało się odczytać odpowiedzi API: \(message)"
        case .transport(let message): "Błąd sieci: \(message)"
        case .noResults: "Nie znaleziono wyników."
        }
    }
}
