import Foundation
import SwiftData

enum MALStatus: String, CaseIterable, Identifiable {
    case watching = "Watching"
    case completed = "Completed"
    case onHold = "On-Hold"
    case dropped = "Dropped"
    case planToWatch = "Plan to Watch"

    var id: String { rawValue }
}

enum TitleDisplayStyle: String, CaseIterable, Identifiable {
    case english
    case romaji

    var id: String { rawValue }

    var label: String {
        switch self {
        case .english: "Angielskie"
        case .romaji: "Romaji"
        }
    }
}

@Model
final class AnimeEntry {
    @Attribute(.unique) var uuid: UUID
    /// MyAnimeList's `series_animedb_id`. It is intentionally optional: Kitsu does
    /// not always return a MAL mapping, and those entries are clearly excluded from export.
    var malID: Int?
    var title: String
    var romajiTitle: String
    var englishTitle: String
    var japaneseTitle: String = ""
    var mediaType: String
    var totalEpisodes: Int
    var watchedEpisodes: Int
    var status: String
    var score: Int
    /// Empty string means no date. Dates are stored in MAL's YYYY-MM-DD format.
    var startDate: String
    var finishDate: String
    var comments: String
    var tags: String
    var updateOnImport: Bool

    // Enrichment returned by AniList/Jikan/Kitsu.
    var genres: String
    var themes: String
    var coverImageURL: String
    var bannerImageURL: String
    var synopsis: String
    var season: String
    var year: Int
    /// Full release date supplied by the catalog API, kept separate from the
    /// user's MAL start/finish dates.
    var releaseDate: String?
    var studio: String
    var metadataFetched: Bool

    /// Local change marker used by the "only updated" MAL export mode.
    var needsMALExport: Bool
    /// Snapshot of the last successfully confirmed outbound MAL values. Remote MAL
    /// data never overwrites these fields or the local library automatically.
    var lastMALSyncAt: Date?
    var malUpdatedAt: Date?
    var lastSyncedStatus: String?
    var lastSyncedScore: Int?
    var lastSyncedWatchedEpisodes: Int?
    var createdAt: Date
    var lastModified: Date

    init(
        malID: Int? = nil,
        title: String,
        romajiTitle: String = "",
        englishTitle: String = "",
        japaneseTitle: String = "",
        mediaType: String = "",
        totalEpisodes: Int = 0,
        watchedEpisodes: Int = 0,
        status: MALStatus = .planToWatch,
        score: Int = 0,
        startDate: String = "",
        finishDate: String = "",
        comments: String = "",
        tags: String = "",
        updateOnImport: Bool = false,
        genres: String = "",
        themes: String = "",
        coverImageURL: String = "",
        bannerImageURL: String = "",
        synopsis: String = "",
        season: String = "",
        year: Int = 0,
        releaseDate: String? = nil,
        studio: String = "",
        metadataFetched: Bool = false,
        needsMALExport: Bool = true,
        lastMALSyncAt: Date? = nil,
        malUpdatedAt: Date? = nil,
        lastSyncedStatus: String? = nil,
        lastSyncedScore: Int? = nil,
        lastSyncedWatchedEpisodes: Int? = nil
    ) {
        self.uuid = UUID()
        self.malID = malID
        self.title = title
        self.romajiTitle = romajiTitle
        self.englishTitle = englishTitle
        self.japaneseTitle = japaneseTitle
        self.mediaType = mediaType
        self.totalEpisodes = totalEpisodes
        self.watchedEpisodes = status == .completed && totalEpisodes > 0
            ? totalEpisodes
            : min(max(watchedEpisodes, 0), totalEpisodes > 0 ? totalEpisodes : max(watchedEpisodes, 0))
        self.status = status.rawValue
        self.score = min(max(score, 0), 10)
        self.startDate = MALDate.normalized(startDate)
        self.finishDate = MALDate.normalized(finishDate)
        self.comments = comments
        self.tags = tags
        self.updateOnImport = updateOnImport
        self.genres = genres
        self.themes = themes
        self.coverImageURL = coverImageURL
        self.bannerImageURL = bannerImageURL
        self.synopsis = synopsis
        self.season = season
        self.year = year
        self.releaseDate = releaseDate
        self.studio = studio
        self.metadataFetched = metadataFetched
        self.needsMALExport = needsMALExport
        self.lastMALSyncAt = lastMALSyncAt
        self.malUpdatedAt = malUpdatedAt
        self.lastSyncedStatus = lastSyncedStatus
        self.lastSyncedScore = lastSyncedScore
        self.lastSyncedWatchedEpisodes = lastSyncedWatchedEpisodes
        self.createdAt = Date()
        self.lastModified = Date()
    }

    var malStatus: MALStatus {
        MALStatus(rawValue: status) ?? .planToWatch
    }

    var displayTitle: String {
        if !englishTitle.isEmpty { return englishTitle }
        if !romajiTitle.isEmpty { return romajiTitle }
        return title
    }

    func title(for style: TitleDisplayStyle) -> String {
        switch style {
        case .english:
            if !englishTitle.isEmpty { return englishTitle }
            if !romajiTitle.isEmpty { return romajiTitle }
        case .romaji:
            if !romajiTitle.isEmpty { return romajiTitle }
            if !englishTitle.isEmpty { return englishTitle }
        }
        return title
    }

    var releaseDateDisplay: String? {
        AnimeDate.display(releaseDate)
    }

    var genreItems: [String] {
        genres.split(separator: "|").map(String.init).filter { !$0.isEmpty }
    }

    var progressText: String {
        totalEpisodes > 0 ? "\(watchedEpisodes) / \(totalEpisodes) odc." : "\(watchedEpisodes) odc."
    }

    func markEdited() {
        needsMALExport = true
        lastModified = Date()
    }

    func setStatus(_ newStatus: MALStatus, markAsEdited: Bool = true) {
        status = newStatus.rawValue
        normalizeCompletedProgress()
        if markAsEdited { markEdited() }
    }

    func normalizeCompletedProgress() {
        if malStatus == .completed, totalEpisodes > 0 {
            watchedEpisodes = totalEpisodes
        }
    }
}

enum MALSyncRunStatus: String {
    case prepared
    case running
    case completed
    case partialFailure
    case failed
}

@Model
final class MALSyncRun {
    @Attribute(.unique) var uuid: UUID
    var startedAt: Date
    var finishedAt: Date?
    var status: String
    var backupPath: String
    var uploadedCount: Int
    var importedCount: Int
    var skippedCount: Int
    var failedCount: Int
    var summary: String

    init(status: MALSyncRunStatus = .prepared, backupPath: String = "") {
        uuid = UUID()
        startedAt = Date()
        self.status = status.rawValue
        self.backupPath = backupPath
        uploadedCount = 0
        importedCount = 0
        skippedCount = 0
        failedCount = 0
        summary = ""
    }
}

@Model
final class MALSyncLogItem {
    @Attribute(.unique) var uuid: UUID
    var runID: UUID
    var createdAt: Date
    var malID: Int?
    var title: String
    var actor: String
    var action: String
    var beforeValue: String
    var afterValue: String
    var result: String
    var message: String

    init(
        runID: UUID,
        malID: Int? = nil,
        title: String,
        actor: String,
        action: String,
        beforeValue: String = "",
        afterValue: String = "",
        result: String,
        message: String = ""
    ) {
        uuid = UUID()
        self.runID = runID
        createdAt = Date()
        self.malID = malID
        self.title = title
        self.actor = actor
        self.action = action
        self.beforeValue = beforeValue
        self.afterValue = afterValue
        self.result = result
        self.message = message
    }
}

@Model
final class CalendarAiringCache {
    @Attribute(.unique) var malID: Int
    var episode: Int
    var airingAt: Date
    var title: String
    var titleEnglish: String?
    var romajiTitle: String?
    var coverImageURL: String?
    var fetchedAt: Date

    init(malID: Int, episode: Int, airingAt: Date, title: String, titleEnglish: String?, romajiTitle: String?, coverImageURL: String?) {
        self.malID = malID; self.episode = episode; self.airingAt = airingAt; self.title = title
        self.titleEnglish = titleEnglish; self.romajiTitle = romajiTitle; self.coverImageURL = coverImageURL; fetchedAt = Date()
    }
}

@Model
final class ImportLogItem {
    @Attribute(.unique) var uuid: UUID
    var createdAt: Date
    var lineNumber: Int
    var title: String
    var message: String

    init(lineNumber: Int, title: String, message: String) {
        self.uuid = UUID()
        self.createdAt = Date()
        self.lineNumber = lineNumber
        self.title = title
        self.message = message
    }
}

enum MALDate {
    static func normalized(_ value: String) -> String {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed != "0000-00-00", isValid(trimmed) else { return "" }
        return trimmed
    }

    static func exportValue(_ value: String) -> String {
        isValid(value) ? value : "0000-00-00"
    }

    static func isValid(_ value: String) -> Bool {
        guard value.range(of: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", options: .regularExpression) != nil else {
            return false
        }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.isLenient = false
        guard let date = formatter.date(from: value) else { return false }
        return formatter.string(from: date) == value
    }
}

enum AnimeDate {
    private static let inputFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.isLenient = false
        return formatter
    }()

    private static let outputFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "MMM d, yyyy"
        return formatter
    }()

    /// Uses a fixed English date format, preventing a year such as 2026 from being
    /// rendered with a local thousands separator (for example `2.026`).
    static func display(_ isoDate: String?) -> String? {
        guard let isoDate, let date = inputFormatter.date(from: isoDate) else { return nil }
        return outputFormatter.string(from: date)
    }

    static func display(_ date: Date) -> String {
        outputFormatter.string(from: date)
    }
}
