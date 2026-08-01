import Foundation
import UniformTypeIdentifiers
import SwiftUI

enum ExportScope: String, CaseIterable, Identifiable {
    case changed = "Tylko zmienione w aplikacji"
    case all = "Cała baza"

    var id: String { rawValue }
}

struct MALExportResult {
    let data: Data
    let exportedCount: Int
    let skippedTitles: [String]
}

enum MALXMLExportService {
    static func makeExport(entries: [AnimeEntry], scope: ExportScope) -> MALExportResult {
        let candidates: [AnimeEntry]
        switch scope {
        case .changed:
            candidates = entries.filter(\.needsMALExport)
        case .all:
            candidates = entries
        }
        let skipped = candidates
            .filter { ($0.malID ?? 0) <= 0 }
            .map(\.displayTitle)
            .sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
        let exportable = candidates.filter { ($0.malID ?? 0) > 0 }

        var xml: [String] = [
            "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>",
            "<myanimelist>"
        ]
        for entry in exportable {
            xml += animeXML(entry)
        }
        xml.append("</myanimelist>")
        return MALExportResult(
            data: xml.joined(separator: "\n").data(using: .utf8) ?? Data(),
            exportedCount: exportable.count,
            skippedTitles: skipped
        )
    }

    private static func animeXML(_ entry: AnimeEntry) -> [String] {
        [
            "  <anime>",
            "    <series_animedb_id>\(entry.malID ?? 0)</series_animedb_id>",
            "    <series_title><![CDATA[\(cdata(entry.title))]]></series_title>",
            "    <series_type>\(escape(entry.mediaType))</series_type>",
            "    <series_episodes>\(max(entry.totalEpisodes, 0))</series_episodes>",
            "    <my_id>0</my_id>",
            "    <my_watched_episodes>\(max(entry.watchedEpisodes, 0))</my_watched_episodes>",
            "    <my_start_date>\(MALDate.exportValue(entry.startDate))</my_start_date>",
            "    <my_finish_date>\(MALDate.exportValue(entry.finishDate))</my_finish_date>",
            "    <my_rated></my_rated>",
            "    <my_score>\(min(max(entry.score, 0), 10))</my_score>",
            "    <my_storage></my_storage>",
            "    <my_storage_value>0.00</my_storage_value>",
            "    <my_status>\(escape(entry.malStatus.rawValue))</my_status>",
            "    <my_comments><![CDATA[\(cdata(entry.comments))]]></my_comments>",
            "    <my_times_watched>0</my_times_watched>",
            "    <my_rewatch_value></my_rewatch_value>",
            "    <my_priority>LOW</my_priority>",
            "    <my_tags><![CDATA[\(cdata(entry.tags))]]></my_tags>",
            "    <my_rewatching>0</my_rewatching>",
            "    <my_rewatching_ep>0</my_rewatching_ep>",
            "    <my_discuss>1</my_discuss>",
            "    <my_sns>default</my_sns>",
            "    <update_on_import>1</update_on_import>",
            "  </anime>"
        ]
    }

    private static func cdata(_ value: String) -> String {
        // CDATA cannot contain `]]>`. Close it after preserving the two brackets,
        // then open a new CDATA section for the `>` and the remaining content.
        value.replacingOccurrences(of: "]]>", with: "]]]]><![CDATA[>")
    }

    private static func escape(_ value: String) -> String {
        value
            .replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }
}

struct MALExportDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.xml] }
    var data: Data

    init(data: Data = Data()) {
        self.data = data
    }

    init(configuration: ReadConfiguration) throws {
        data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}
