import Foundation

/// Small actor-isolated HTTP client shared by all providers. It centralizes timeouts,
/// response classification, retry/backoff and the process-local TTL cache.
actor AnimeHTTPClient {
    private struct CachedResponse: Sendable {
        let data: Data
        let expiresAt: Date
    }

    private let session: URLSession
    private let defaultTimeout: TimeInterval
    private let maxAttempts: Int
    private var cache: [String: CachedResponse] = [:]

    init(session: URLSession = .shared, timeout: TimeInterval = 20, maxAttempts: Int = 3) {
        self.session = session
        self.defaultTimeout = timeout
        self.maxAttempts = max(1, maxAttempts)
    }

    func data(
        for originalRequest: URLRequest,
        cacheTTL: TimeInterval = 120,
        cacheable: Bool? = nil
    ) async throws -> Data {
        var request = originalRequest
        request.timeoutInterval = request.timeoutInterval > 0 ? request.timeoutInterval : defaultTimeout
        let cacheKey = makeCacheKey(for: request)
        let defaultCacheable = request.httpMethod?.uppercased() == "GET"
        let isCacheable = (cacheable ?? defaultCacheable) && cacheTTL > 0

        if isCacheable, let cached = cache[cacheKey] {
            if cached.expiresAt > Date() { return cached.data }
            cache[cacheKey] = nil
        }

        for attempt in 0..<maxAttempts {
            do {
                let (data, response) = try await session.data(for: request)
                guard let http = response as? HTTPURLResponse else {
                    throw AnimeAPIError.transport("Odpowiedź nie jest HTTP.")
                }

                if (200...299).contains(http.statusCode) {
                    if isCacheable {
                        cache[cacheKey] = CachedResponse(data: data, expiresAt: Date().addingTimeInterval(cacheTTL))
                    }
                    return data
                }

                if http.statusCode == 429 {
                    let error = AnimeAPIError.rateLimited(retryAfter: retryAfter(from: http))
                    if attempt < maxAttempts - 1 {
                        try await sleepBeforeRetry(attempt: attempt, retryAfter: retryAfter(from: http))
                        continue
                    }
                    throw error
                }

                if (500...599).contains(http.statusCode) {
                    if attempt < maxAttempts - 1 {
                        try await sleepBeforeRetry(attempt: attempt, retryAfter: retryAfter(from: http))
                        continue
                    }
                    throw AnimeAPIError.serverUnavailable(statusCode: http.statusCode)
                }

                switch http.statusCode {
                case 401, 403: throw AnimeAPIError.unauthorized
                case 404: throw AnimeAPIError.notFound
                default: throw AnimeAPIError.invalidResponse(statusCode: http.statusCode)
                }
            } catch let error as AnimeAPIError {
                throw error
            } catch let error as URLError where error.code == .timedOut {
                if attempt < maxAttempts - 1 {
                    try await sleepBeforeRetry(attempt: attempt, retryAfter: nil)
                    continue
                }
                throw AnimeAPIError.timeout
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                if attempt < maxAttempts - 1 {
                    try await sleepBeforeRetry(attempt: attempt, retryAfter: nil)
                    continue
                }
                throw AnimeAPIError.transport(error.localizedDescription)
            }
        }
        throw AnimeAPIError.serverUnavailable(statusCode: 503)
    }

    func removeAllCachedResponses() {
        cache.removeAll()
    }

    private func makeCacheKey(for request: URLRequest) -> String {
        let method = request.httpMethod?.uppercased() ?? "GET"
        let url = request.url?.absoluteString ?? ""
        let body = request.httpBody?.base64EncodedString() ?? ""
        return "\(method)|\(url)|\(body)"
    }

    private func retryAfter(from response: HTTPURLResponse) -> TimeInterval? {
        if let seconds = response.value(forHTTPHeaderField: "Retry-After").flatMap(TimeInterval.init) {
            return max(0, seconds)
        }
        guard let value = response.value(forHTTPHeaderField: "Retry-After") else { return nil }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return formatter.date(from: value).map { max(0, $0.timeIntervalSinceNow) }
    }

    private func sleepBeforeRetry(attempt: Int, retryAfter: TimeInterval?) async throws {
        // Exponential backoff 0.5s, 1s, 2s… with a cap; Retry-After wins when supplied.
        let backoff = min(8, 0.5 * pow(2, Double(attempt)))
        let seconds = min(30, retryAfter ?? backoff)
        try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
    }
}

extension JSONDecoder {
    static var animeAPI: JSONDecoder {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return decoder
    }
}
