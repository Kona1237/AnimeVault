import SwiftUI
import SwiftData
import AppKit
import UniformTypeIdentifiers

struct ExportMALSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    let entries: [AnimeEntry]

    @State private var scope: ExportScope = .changed
    @State private var showingSavePanel = false
    @State private var showingTitlesSavePanel = false
    @State private var savedPath = ""
    @State private var saveError = ""
    @State private var titleStatus: MALStatus = .completed
    @AppStorage("titleDisplayStyle") private var titleDisplayStyleRaw = TitleDisplayStyle.english.rawValue

    private var preview: MALExportResult {
        MALXMLExportService.makeExport(entries: entries, scope: scope)
    }

    private var titleStyle: TitleDisplayStyle {
        TitleDisplayStyle(rawValue: titleDisplayStyleRaw) ?? .english
    }

    private var statusTitles: [String] {
        entries
            .filter { $0.malStatus == titleStatus }
            .map { $0.title(for: titleStyle) }
            .sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
    }

    private var statusTitlesText: String {
        statusTitles.joined(separator: "\n")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("Eksport ocen do MyAnimeList")
                .font(.title2.bold())
            Picker("Zakres", selection: $scope) {
                ForEach(ExportScope.allCases) { option in
                    Text(option.rawValue).tag(option)
                }
            }
            .pickerStyle(.radioGroup)

            Divider()
            summary

            if !preview.skippedTitles.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Label("Te wpisy zostaną pominięte: nie mają MAL ID.", systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(.red)
                    ScrollView {
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(preview.skippedTitles, id: \.self) { title in
                                Text("• \(title)").font(.callout)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(maxHeight: 120)
                }
                .padding(12)
                .background(.red.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
            }

            Text("Plik używa UTF-8, CDATA dla tytułów/komentarzy i zawsze zapisuje `<update_on_import>1</update_on_import>`.")
                .font(.caption)
                .foregroundStyle(.secondary)

            GroupBox("Eksport samych tytułów") {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Picker("Status", selection: $titleStatus) {
                            ForEach(MALStatus.allCases) { status in
                                Text(status.rawValue).tag(status)
                            }
                        }
                        .frame(maxWidth: 300)
                        Spacer()
                        Text("\(statusTitles.count) tytułów")
                            .foregroundStyle(.secondary)
                    }
                    Text("Jeden tytuł w linii, w aktualnie wybranym języku: \(titleStyle.label.lowercased()).")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    HStack {
                        Button("Kopiuj tytuły", systemImage: "doc.on.doc") { copyStatusTitles() }
                            .disabled(statusTitles.isEmpty)
                        Button("Zapisz tytuły jako TXT…", systemImage: "doc.badge.arrow.up") {
                            showingTitlesSavePanel = true
                        }
                        .disabled(statusTitles.isEmpty)
                    }
                }
                .padding(.top, 4)
            }

            if !savedPath.isEmpty {
                VStack(alignment: .leading, spacing: 7) {
                    Label("Plik zapisany", systemImage: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                    Text(savedPath)
                        .font(.caption.monospaced())
                        .textSelection(.enabled)
                    Button("Kopiuj ścieżkę") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(savedPath, forType: .string)
                    }
                }
                .padding(12)
                .background(.green.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
            }

            if !saveError.isEmpty {
                Text(saveError).font(.caption).foregroundStyle(.red)
            }

            HStack {
                Spacer()
                Button("Zamknij") { dismiss() }
                Button("Zapisz XML…") { showingSavePanel = true }
                    .buttonStyle(.borderedProminent)
                    .disabled(preview.exportedCount == 0)
            }
        }
        .padding(22)
        .frame(width: 560)
        .fileExporter(
            isPresented: $showingSavePanel,
            document: MALExportDocument(data: preview.data),
            contentType: .xml,
            defaultFilename: "anime-vault-mal-export"
        ) { result in
            switch result {
            case .success(let url):
                savedPath = url.path
                markExported()
            case .failure(let error):
                saveError = error.localizedDescription
            }
        }
        .fileExporter(
            isPresented: $showingTitlesSavePanel,
            document: PlainTextExportDocument(text: statusTitlesText),
            contentType: .plainText,
            defaultFilename: "anime-vault-\(titleStatus.rawValue.lowercased().replacingOccurrences(of: " ", with: "-"))"
        ) { result in
            switch result {
            case .success(let url):
                savedPath = url.path
            case .failure(let error):
                saveError = error.localizedDescription
            }
        }
    }

    private var summary: some View {
        HStack(spacing: 22) {
            VStack(alignment: .leading) {
                Text("\(preview.exportedCount)")
                    .font(.system(size: 32, weight: .bold, design: .rounded))
                Text("anime do eksportu")
                    .foregroundStyle(.secondary)
            }
            VStack(alignment: .leading) {
                Text("\(preview.skippedTitles.count)")
                    .font(.system(size: 32, weight: .bold, design: .rounded))
                    .foregroundStyle(preview.skippedTitles.isEmpty ? Color.secondary : Color.red)
                Text("pominiętych bez MAL ID")
                    .foregroundStyle(.secondary)
            }
        }
    }

    private func markExported() {
        let candidates = scope == .all ? entries : entries.filter(\.needsMALExport)
        for entry in candidates where (entry.malID ?? 0) > 0 {
            entry.needsMALExport = false
        }
        try? modelContext.save()
    }

    private func copyStatusTitles() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(statusTitlesText, forType: .string)
    }
}

private struct PlainTextExportDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    let text: String

    init(text: String) {
        self.text = text
    }

    init(configuration: ReadConfiguration) throws {
        let data = configuration.file.regularFileContents ?? Data()
        text = String(data: data, encoding: .utf8) ?? ""
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: text.data(using: .utf8) ?? Data())
    }
}
