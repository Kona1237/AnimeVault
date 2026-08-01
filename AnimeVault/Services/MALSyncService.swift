import Foundation
import SwiftData

struct MALRemoteEntry: Codable, Identifiable, Hashable, Sendable {
    var id: Int { malID }
    let malID: Int
    let title: String
    let status: String
    let score: Int
    let watchedEpisodes: Int
    let updatedAt: Date?

    var compactDescription: String {
        "status=\(status), score=\(score), episodes=\(watchedEpisodes)"
    }
}

enum MALSyncHTTPError: LocalizedError, Sendable {
    case status(Int, String)
    case rateLimited(TimeInterval?)
    case invalidResponse

    var errorDescription: String? {
        switch self {
        case .status(let code, let body): "MAL HTTP \(code): \(body.prefix(240))"
        case .rateLimited: "MAL ograniczył liczbę zapytań."
        case .invalidResponse: "MAL zwrócił nieprawidłową odpowiedź."
        }
    }
}

actor MALUserAPIClient {
    static let shared = MALUserAPIClient()

    private struct ListResponse: Decodable {
        struct Item: Decodable {
            struct Node: Decodable { let id: Int; let title: String }
            struct ListStatus: Decodable {
                let status: String
                let score: Int
                let numEpisodesWatched: Int
                let updatedAt: String?
            }
            let node: Node
            let listStatus: ListStatus
        }
        struct Paging: Decodable { let next: String? }
        let data: [Item]
        let paging: Paging?
    }

    private struct UpdateResponse: Decodable {
        let status: String
        let score: Int
        let numEpisodesWatched: Int
        let updatedAt: String?
    }

    func isConnected() -> Bool {
        (try? MALSecureStore.loadToken()) != nil
    }

    func disconnect() throws {
        try MALSecureStore.deleteToken()
    }

    func fetchAllAnime() async throws -> [MALRemoteEntry] {
        var components = URLComponents(string: "https://api.myanimelist.net/v2/users/@me/animelist")!
        components.queryItems = [
            URLQueryItem(name: "fields", value: "list_status"),
            URLQueryItem(name: "limit", value: "1000"),
            URLQueryItem(name: "offset", value: "0")
        ]
        guard var url = components.url else { throw MALSyncHTTPError.invalidResponse }
        var result: [MALRemoteEntry] = []
        repeat {
            var request = URLRequest(url: url)
            request.httpMethod = "GET"
            request.setValue("application/json", forHTTPHeaderField: "Accept")
            let data = try await authorizedData(for: request)
            let page = try JSONDecoder.animeAPI.decode(ListResponse.self, from: data)
            result += page.data.map { item in
                MALRemoteEntry(
                    malID: item.node.id,
                    title: item.node.title,
                    status: item.listStatus.status,
                    score: item.listStatus.score,
                    watchedEpisodes: item.listStatus.numEpisodesWatched,
                    updatedAt: item.listStatus.updatedAt.flatMap(Self.parseISODate)
                )
            }
            guard let next = page.paging?.next, let nextURL = URL(string: next) else { break }
            url = nextURL
        } while true
        return result
    }

    func updateAnime(
        malID: Int,
        status: String,
        score: Int,
        watchedEpisodes: Int
    ) async throws -> MALRemoteEntry {
        do {
            return try await performUpdate(
                malID: malID,
                method: "PUT",
                status: status,
                score: score,
                watchedEpisodes: watchedEpisodes
            )
        } catch MALSyncHTTPError.status(let code, _) where code == 405 {
            // Current OpenAPI renders PATCH while MAL's own request sample still uses
            // PUT. Keep the inconsistency isolated and fall back only on HTTP 405.
            return try await performUpdate(
                malID: malID,
                method: "PATCH",
                status: status,
                score: score,
                watchedEpisodes: watchedEpisodes
            )
        }
    }

    private func performUpdate(
        malID: Int,
        method: String,
        status: String,
        score: Int,
        watchedEpisodes: Int
    ) async throws -> MALRemoteEntry {
        var form = URLComponents()
        form.queryItems = [
            URLQueryItem(name: "status", value: status),
            URLQueryItem(name: "score", value: String(min(max(score, 0), 10))),
            URLQueryItem(name: "num_watched_episodes", value: String(max(watchedEpisodes, 0)))
        ]
        let url = URL(string: "https://api.myanimelist.net/v2/anime/\(malID)/my_list_status")!
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.timeoutInterval = 30
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = form.percentEncodedQuery?.data(using: .utf8)
        let data = try await authorizedData(for: request)
        let value = try JSONDecoder.animeAPI.decode(UpdateResponse.self, from: data)
        return MALRemoteEntry(
            malID: malID,
            title: "",
            status: value.status,
            score: value.score,
            watchedEpisodes: value.numEpisodesWatched,
            updatedAt: value.updatedAt.flatMap(Self.parseISODate)
        )
    }

    private func authorizedData(for original: URLRequest) async throws -> Data {
        var refreshedAfter401 = false
        for attempt in 0..<3 {
            var request = original
            let token = try await MALTokenManager.shared.validAccessToken(forceRefresh: refreshedAfter401)
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse else { throw MALSyncHTTPError.invalidResponse }
            if (200...299).contains(http.statusCode) { return data }
            if http.statusCode == 401, !refreshedAfter401 {
                refreshedAfter401 = true
                continue
            }
            if http.statusCode == 429 {
                let delay = http.value(forHTTPHeaderField: "Retry-After").flatMap(TimeInterval.init)
                if attempt < 2 {
                    try await Task.sleep(for: .seconds(min(delay ?? pow(2, Double(attempt + 1)), 30)))
                    continue
                }
                throw MALSyncHTTPError.rateLimited(delay)
            }
            if (500...599).contains(http.statusCode), attempt < 2 {
                try await Task.sleep(for: .seconds(pow(2, Double(attempt + 1))))
                continue
            }
            throw MALSyncHTTPError.status(http.statusCode, String(data: data, encoding: .utf8) ?? "")
        }
        throw MALSyncHTTPError.invalidResponse
    }

    private static func parseISODate(_ value: String) -> Date? {
        ISO8601DateFormatter().date(from: value)
    }
}

struct MALUploadCandidate: Identifiable, Hashable, Sendable {
    let localID: UUID
    let malID: Int
    let title: String
    let status: String
    let score: Int
    let watchedEpisodes: Int
    let remoteBefore: MALRemoteEntry?
    var id: UUID { localID }

    var localDescription: String {
        "status=\(status), score=\(score), episodes=\(watchedEpisodes)"
    }
}

struct MALSyncDifference: Identifiable, Hashable, Sendable {
    let malID: Int
    let title: String
    let local: String
    let remote: String
    var id: Int { malID }
}

struct MALSyncPlan: Sendable {
    let uploads: [MALUploadCandidate]
    let additions: [MALRemoteEntry]
    let differences: [MALSyncDifference]
    let skippedWithoutMALID: [String]
    let remoteEntries: [MALRemoteEntry]
    let backupURL: URL
}

private struct MALBackupRecord: Codable {
    let uuid: UUID
    let malID: Int?
    let title: String
    let romajiTitle: String
    let englishTitle: String
    let japaneseTitle: String?
    let mediaType: String
    let totalEpisodes: Int
    let watchedEpisodes: Int
    let status: String
    let score: Int
    let startDate: String
    let finishDate: String
    let comments: String
    let tags: String
    let updateOnImport: Bool
    let genres: String
    let themes: String
    let coverImageURL: String
    let bannerImageURL: String
    let synopsis: String
    let season: String
    let year: Int
    let releaseDate: String?
    let studio: String
    let metadataFetched: Bool
    let needsMALExport: Bool
    let lastMALSyncAt: Date?
    let malUpdatedAt: Date?
    let lastSyncedStatus: String?
    let lastSyncedScore: Int?
    let lastSyncedWatchedEpisodes: Int?
    let createdAt: Date
    let lastModified: Date

    init(_ entry: AnimeEntry) {
        uuid = entry.uuid
        malID = entry.malID
        title = entry.title
        romajiTitle = entry.romajiTitle
        englishTitle = entry.englishTitle
        japaneseTitle = entry.japaneseTitle
        mediaType = entry.mediaType
        totalEpisodes = entry.totalEpisodes
        watchedEpisodes = entry.watchedEpisodes
        status = entry.status
        score = entry.score
        startDate = entry.startDate
        finishDate = entry.finishDate
        comments = entry.comments
        tags = entry.tags
        updateOnImport = entry.updateOnImport
        genres = entry.genres
        themes = entry.themes
        coverImageURL = entry.coverImageURL
        bannerImageURL = entry.bannerImageURL
        synopsis = entry.synopsis
        season = entry.season
        year = entry.year
        releaseDate = entry.releaseDate
        studio = entry.studio
        metadataFetched = entry.metadataFetched
        needsMALExport = entry.needsMALExport
        lastMALSyncAt = entry.lastMALSyncAt
        malUpdatedAt = entry.malUpdatedAt
        lastSyncedStatus = entry.lastSyncedStatus
        lastSyncedScore = entry.lastSyncedScore
        lastSyncedWatchedEpisodes = entry.lastSyncedWatchedEpisodes
        createdAt = entry.createdAt
        lastModified = entry.lastModified
    }
}

private struct MALBackupPayload: Codable {
    let schemaVersion: Int
    let createdAt: Date
    let reason: String
    let entries: [MALBackupRecord]
}

enum MALBackupService {
    static func createBackup(
        entries: [AnimeEntry],
        reason: String,
        remoteEntries: [MALRemoteEntry] = []
    ) throws -> URL {
        let root = try backupRoot()
        let stamp = ISO8601DateFormatter().string(from: Date()).replacingOccurrences(of: ":", with: "-")
        let directory = root.appendingPathComponent("\(reason)-\(stamp)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)

        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        let payload = MALBackupPayload(
            schemaVersion: 1,
            createdAt: Date(),
            reason: reason,
            entries: entries.map(MALBackupRecord.init)
        )
        try encoder.encode(payload).write(
            to: directory.appendingPathComponent("library.json"),
            options: .atomic
        )
        let xml = MALXMLExportService.makeExport(entries: entries, scope: .all).data
        try xml.write(to: directory.appendingPathComponent("mal-export.xml"), options: .atomic)
        if !remoteEntries.isEmpty {
            try encoder.encode(remoteEntries).write(
                to: directory.appendingPathComponent("mal-remote-before.json"),
                options: .atomic
            )
        }
        return directory
    }

    static func ensureDailyBackup(entries: [AnimeEntry]) throws -> URL? {
        let defaults = UserDefaults.standard
        if let last = defaults.object(forKey: "lastDailyLibraryBackup") as? Date,
           Calendar.current.isDateInToday(last) { return nil }
        let url = try createBackup(entries: entries, reason: "Daily")
        defaults.set(Date(), forKey: "lastDailyLibraryBackup")
        return url
    }

    static func availableBackups() -> [URL] {
        guard let root = try? backupRoot() else { return [] }
        return (try? FileManager.default.contentsOfDirectory(
            at: root,
            includingPropertiesForKeys: [.creationDateKey],
            options: [.skipsHiddenFiles]
        ))?.filter { FileManager.default.fileExists(atPath: $0.appendingPathComponent("library.json").path) }
            .sorted { $0.lastPathComponent > $1.lastPathComponent } ?? []
    }

    @MainActor
    static func restoreBackup(at directory: URL, context: ModelContext) throws {
        let data = try Data(contentsOf: directory.appendingPathComponent("library.json"))
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let payload = try decoder.decode(MALBackupPayload.self, from: data)
        let current = try context.fetch(FetchDescriptor<AnimeEntry>())
        _ = try createBackup(entries: current, reason: "BeforeRestore")
        current.forEach(context.delete)
        for record in payload.entries {
            let status = MALStatus(rawValue: record.status) ?? .planToWatch
            let entry = AnimeEntry(
                malID: record.malID,
                title: record.title,
                romajiTitle: record.romajiTitle,
                englishTitle: record.englishTitle,
                japaneseTitle: record.japaneseTitle ?? "",
                mediaType: record.mediaType,
                totalEpisodes: record.totalEpisodes,
                watchedEpisodes: record.watchedEpisodes,
                status: status,
                score: record.score,
                startDate: record.startDate,
                finishDate: record.finishDate,
                comments: record.comments,
                tags: record.tags,
                updateOnImport: record.updateOnImport,
                genres: record.genres,
                themes: record.themes,
                coverImageURL: record.coverImageURL,
                bannerImageURL: record.bannerImageURL,
                synopsis: record.synopsis,
                season: record.season,
                year: record.year,
                releaseDate: record.releaseDate,
                studio: record.studio,
                metadataFetched: record.metadataFetched,
                needsMALExport: record.needsMALExport,
                lastMALSyncAt: record.lastMALSyncAt,
                malUpdatedAt: record.malUpdatedAt,
                lastSyncedStatus: record.lastSyncedStatus,
                lastSyncedScore: record.lastSyncedScore,
                lastSyncedWatchedEpisodes: record.lastSyncedWatchedEpisodes
            )
            entry.uuid = record.uuid
            entry.createdAt = record.createdAt
            entry.lastModified = record.lastModified
            context.insert(entry)
        }
        try context.save()
    }

    private static func backupRoot() throws -> URL {
        let support = try FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        )
        let root = support.appendingPathComponent("AnimeVault/Backups/LibrarySnapshots", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }
}

@MainActor
final class MALSyncEngine {
    private let api: MALUserAPIClient

    init(api: MALUserAPIClient = .shared) {
        self.api = api
    }

    func prepare(entries: [AnimeEntry]) async throws -> MALSyncPlan {
        let remote = try await api.fetchAllAnime()
        let backup = try MALBackupService.createBackup(
            entries: entries,
            reason: "BeforeSync",
            remoteEntries: remote
        )
        let localByMALID = entries.reduce(into: [Int: AnimeEntry]()) { result, entry in
            guard let malID = entry.malID, result[malID] == nil else { return }
            result[malID] = entry
        }
        let remoteByMALID = Dictionary(uniqueKeysWithValues: remote.map { ($0.malID, $0) })

        let uploads = entries.compactMap { entry -> MALUploadCandidate? in
            guard entry.needsMALExport, let malID = entry.malID, malID > 0 else { return nil }
            return MALUploadCandidate(
                localID: entry.uuid,
                malID: malID,
                title: entry.displayTitle,
                status: entry.malStatus.apiValue,
                score: entry.score,
                watchedEpisodes: entry.watchedEpisodes,
                remoteBefore: remoteByMALID[malID]
            )
        }.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }

        let additions = remote.filter { localByMALID[$0.malID] == nil }
            .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        let differences = remote.compactMap { item -> MALSyncDifference? in
            guard let local = localByMALID[item.malID] else { return nil }
            let localValue = "status=\(local.malStatus.apiValue), score=\(local.score), episodes=\(local.watchedEpisodes)"
            guard localValue != item.compactDescription else { return nil }
            return MALSyncDifference(
                malID: item.malID,
                title: local.displayTitle,
                local: localValue,
                remote: item.compactDescription
            )
        }.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        let skipped = entries.filter { $0.needsMALExport && ($0.malID ?? 0) <= 0 }.map(\.displayTitle)
        return MALSyncPlan(
            uploads: uploads,
            additions: additions,
            differences: differences,
            skippedWithoutMALID: skipped,
            remoteEntries: remote,
            backupURL: backup
        )
    }

    func execute(
        plan: MALSyncPlan,
        uploadIDs: Set<UUID>,
        additionIDs: Set<Int>,
        context: ModelContext
    ) async -> MALSyncRun {
        let run = MALSyncRun(status: .running, backupPath: plan.backupURL.path)
        context.insert(run)
        try? context.save()

        let localEntries = (try? context.fetch(FetchDescriptor<AnimeEntry>())) ?? []
        for candidate in plan.uploads where uploadIDs.contains(candidate.localID) {
            do {
                let response = try await api.updateAnime(
                    malID: candidate.malID,
                    status: candidate.status,
                    score: candidate.score,
                    watchedEpisodes: candidate.watchedEpisodes
                )
                if let entry = localEntries.first(where: { $0.uuid == candidate.localID }) {
                    entry.needsMALExport = false
                    entry.lastMALSyncAt = Date()
                    entry.malUpdatedAt = response.updatedAt
                    entry.lastSyncedStatus = entry.status
                    entry.lastSyncedScore = entry.score
                    entry.lastSyncedWatchedEpisodes = entry.watchedEpisodes
                }
                run.uploadedCount += 1
                context.insert(MALSyncLogItem(
                    runID: run.uuid,
                    malID: candidate.malID,
                    title: candidate.title,
                    actor: "AnimeVault → MAL",
                    action: "Aktualizacja statusu, oceny i postępu",
                    beforeValue: candidate.remoteBefore?.compactDescription ?? "brak wpisu na MAL",
                    afterValue: candidate.localDescription,
                    result: "success",
                    message: "MAL potwierdził zapis."
                ))
            } catch {
                run.failedCount += 1
                context.insert(MALSyncLogItem(
                    runID: run.uuid,
                    malID: candidate.malID,
                    title: candidate.title,
                    actor: "AnimeVault → MAL",
                    action: "Aktualizacja statusu, oceny i postępu",
                    beforeValue: candidate.remoteBefore?.compactDescription ?? "",
                    afterValue: candidate.localDescription,
                    result: "error",
                    message: error.localizedDescription
                ))
            }
            try? context.save()
        }

        for remote in plan.additions where additionIDs.contains(remote.malID) {
            guard !localEntries.contains(where: { $0.malID == remote.malID }) else { continue }
            let entry = AnimeEntry(
                malID: remote.malID,
                title: remote.title,
                romajiTitle: remote.title,
                watchedEpisodes: 0,
                status: MALStatus(apiValue: remote.status) ?? .planToWatch,
                score: 0,
                metadataFetched: false,
                needsMALExport: false,
                lastMALSyncAt: Date(),
                malUpdatedAt: remote.updatedAt,
                lastSyncedStatus: MALStatus(apiValue: remote.status)?.rawValue,
                lastSyncedScore: 0,
                lastSyncedWatchedEpisodes: 0
            )
            context.insert(entry)
            run.importedCount += 1
            context.insert(MALSyncLogItem(
                runID: run.uuid,
                malID: remote.malID,
                title: remote.title,
                actor: "MAL → AnimeVault",
                action: "Dodanie brakującego anime — wyłącznie status",
                beforeValue: "brak lokalnie",
                afterValue: "status=\(entry.status), score=0, episodes=0",
                result: "success",
                message: "Ocena i postęp z MAL nie zostały skopiowane."
            ))
            try? context.save()
        }

        for difference in plan.differences {
            context.insert(MALSyncLogItem(
                runID: run.uuid,
                malID: difference.malID,
                title: difference.title,
                actor: "MAL → AnimeVault",
                action: "Wykryto różnicę — brak automatycznej zmiany",
                beforeValue: difference.remote,
                afterValue: difference.local,
                result: "ignored",
                message: "AnimeVault jest bazą nadrzędną."
            ))
        }
        run.skippedCount = plan.skippedWithoutMALID.count + plan.differences.count
        run.finishedAt = Date()
        run.status = run.failedCount == 0 ? MALSyncRunStatus.completed.rawValue : MALSyncRunStatus.partialFailure.rawValue
        run.summary = "Wysłano \(run.uploadedCount), dodano lokalnie \(run.importedCount), błędy \(run.failedCount), bez zmian \(run.skippedCount)."
        try? context.save()
        return run
    }
}

private extension MALStatus {
    var apiValue: String {
        switch self {
        case .watching: "watching"
        case .completed: "completed"
        case .onHold: "on_hold"
        case .dropped: "dropped"
        case .planToWatch: "plan_to_watch"
        }
    }

    init?(apiValue: String) {
        switch apiValue {
        case "watching": self = .watching
        case "completed": self = .completed
        case "on_hold": self = .onHold
        case "dropped": self = .dropped
        case "plan_to_watch": self = .planToWatch
        default: return nil
        }
    }
}
