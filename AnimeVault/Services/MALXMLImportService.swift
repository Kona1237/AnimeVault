import Foundation
import SwiftData

struct ImportIssue: Identifiable, Equatable {
    let id = UUID()
    let lineNumber: Int
    let title: String
    let message: String
}

struct MALImportSummary: Identifiable {
    let id = UUID()
    let importedCount: Int
    let updatedCount: Int
    let issues: [ImportIssue]
    /// Valid MAL IDs from the imported file; used to enrich catalog metadata after
    /// the transaction is saved without touching list status, score or comments.
    let processedMALIDs: [Int]
}

enum MALImportError: LocalizedError {
    case invalidFormat
    case unreadableFile

    var errorDescription: String? {
        switch self {
        case .invalidFormat: "Nieprawidłowy format pliku MAL XML"
        case .unreadableFile: "Nie udało się odczytać pliku XML"
        }
    }
}

private struct MALAnimeRecord {
    let fields: [String: String]
    let lineNumber: Int

    var title: String { fields["series_title"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "" }
}

private final class MALXMLParser: NSObject, XMLParserDelegate {
    private let acceptedFields: Set<String> = [
        "series_animedb_id", "series_title", "series_type", "series_episodes",
        "my_watched_episodes", "my_status", "my_score", "my_start_date",
        "my_finish_date", "my_comments", "my_tags", "update_on_import"
    ]
    private(set) var records: [MALAnimeRecord] = []
    private var currentFields: [String: String] = [:]
    private var currentElement = ""
    private var characters = ""
    private var animeLine = 0
    private var rootSeen = false
    private var rootClosed = false
    private var insideAnime = false
    private var structuralFailure = false

    func parse(_ data: Data) throws -> [MALAnimeRecord] {
        let parser = XMLParser(data: data)
        parser.delegate = self
        let succeeded = parser.parse()
        guard succeeded, !structuralFailure, rootSeen, rootClosed, !records.isEmpty else {
            throw MALImportError.invalidFormat
        }
        return records
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        if !rootSeen {
            guard elementName == "myanimelist" else {
                structuralFailure = true
                parser.abortParsing()
                return
            }
            rootSeen = true
            return
        }

        if elementName == "anime" {
            guard !rootClosed else {
                structuralFailure = true
                parser.abortParsing()
                return
            }
            insideAnime = true
            currentFields = [:]
            animeLine = parser.lineNumber
            return
        }

        guard insideAnime, acceptedFields.contains(elementName) else { return }
        currentElement = elementName
        characters = ""
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        guard insideAnime, !currentElement.isEmpty else { return }
        characters += string
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        if elementName == "anime", insideAnime {
            records.append(MALAnimeRecord(fields: currentFields, lineNumber: animeLine))
            insideAnime = false
            currentElement = ""
            return
        }
        if elementName == "myanimelist" {
            rootClosed = true
            return
        }
        guard insideAnime, elementName == currentElement else { return }
        currentFields[elementName] = characters.trimmingCharacters(in: .whitespacesAndNewlines)
        currentElement = ""
        characters = ""
    }
}

@MainActor
enum MALXMLImportService {
    static func importData(_ data: Data, into context: ModelContext) throws -> MALImportSummary {
        let records = try MALXMLParser().parse(data)
        let existing = try context.fetch(FetchDescriptor<AnimeEntry>())
        var byMALID = Dictionary(uniqueKeysWithValues: existing.compactMap { entry in
            entry.malID.map { ($0, entry) }
        })
        var imported = 0
        var updated = 0
        var issues: [ImportIssue] = []
        var processedMALIDs: [Int] = []

        for record in records {
            let rawID = record.fields["series_animedb_id"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard let malID = Int(rawID), malID > 0 else {
                let issue = ImportIssue(
                    lineNumber: record.lineNumber,
                    title: record.title.isEmpty ? "(brak tytułu)" : record.title,
                    message: "Brak lub nieprawidłowe series_animedb_id — rekord pominięty."
                )
                issues.append(issue)
                context.insert(ImportLogItem(lineNumber: issue.lineNumber, title: issue.title, message: issue.message))
                continue
            }

            let entry: AnimeEntry
            if let found = byMALID[malID] {
                entry = found
                updated += 1
            } else {
                entry = AnimeEntry(malID: malID, title: record.title, needsMALExport: false)
                context.insert(entry)
                byMALID[malID] = entry
                imported += 1
            }
            apply(record: record, to: entry, malID: malID)
            processedMALIDs.append(malID)
        }

        try context.save()
        return MALImportSummary(
            importedCount: imported,
            updatedCount: updated,
            issues: issues,
            processedMALIDs: Array(Set(processedMALIDs)).sorted()
        )
    }

    private static func apply(record: MALAnimeRecord, to entry: AnimeEntry, malID: Int) {
        let fields = record.fields
        let importedTitle = fields["series_title"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        entry.malID = malID
        entry.title = importedTitle.isEmpty ? entry.title : importedTitle
        entry.romajiTitle = importedTitle.isEmpty ? entry.romajiTitle : importedTitle
        entry.mediaType = fields["series_type"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        entry.totalEpisodes = nonNegativeInt(fields["series_episodes"])
        entry.watchedEpisodes = nonNegativeInt(fields["my_watched_episodes"])
        entry.status = MALStatus(rawValue: fields["my_status"] ?? "")?.rawValue ?? MALStatus.planToWatch.rawValue
        entry.normalizeCompletedProgress()
        entry.score = min(max(nonNegativeInt(fields["my_score"]), 0), 10)
        entry.startDate = MALDate.normalized(fields["my_start_date"] ?? "")
        entry.finishDate = MALDate.normalized(fields["my_finish_date"] ?? "")
        entry.comments = fields["my_comments"] ?? ""
        entry.tags = fields["my_tags"] ?? ""
        entry.updateOnImport = (fields["update_on_import"] ?? "0") == "1"
        entry.needsMALExport = false
        entry.lastModified = Date()
    }

    private static func nonNegativeInt(_ value: String?) -> Int {
        max(Int(value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "") ?? 0, 0)
    }
}
