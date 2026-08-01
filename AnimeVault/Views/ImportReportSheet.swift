import SwiftUI

struct ImportReportSheet: View {
    @Environment(\.dismiss) private var dismiss
    let summary: MALImportSummary

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("Wynik importu MAL")
                .font(.title2.bold())
            HStack(spacing: 24) {
                metric("\(summary.importedCount)", "nowych wpisów", color: .green)
                metric("\(summary.updatedCount)", "zaktualizowanych", color: .blue)
                metric("\(summary.issues.count)", "pominiętych", color: summary.issues.isEmpty ? .secondary : .red)
            }
            if !summary.processedMALIDs.isEmpty {
                Label("Pobieranie dodatkowych danych katalogowych dla \(summary.processedMALIDs.count) anime uruchomiono w tle.", systemImage: "arrow.triangle.2.circlepath")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if summary.issues.isEmpty {
                Label("Import zakończony bez błędów.", systemImage: "checkmark.circle.fill")
                    .foregroundStyle(.green)
            } else {
                Text("Pominięte / błędne rekordy")
                    .font(.headline)
                List(summary.issues) { issue in
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Linia \(issue.lineNumber) · \(issue.title)")
                            .font(.headline)
                            .foregroundStyle(.red)
                        Text(issue.message)
                            .font(.callout)
                    }
                    .padding(.vertical, 3)
                }
                .frame(minHeight: 130, maxHeight: 270)
            }
            HStack {
                Spacer()
                Button("Gotowe") { dismiss() }
                    .keyboardShortcut(.defaultAction)
            }
        }
        .padding(22)
        .frame(width: 610)
    }

    private func metric(_ value: String, _ label: String, color: Color) -> some View {
        VStack(alignment: .leading) {
            Text(value).font(.system(size: 30, weight: .bold, design: .rounded)).foregroundStyle(color)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
    }
}

struct ImportLogSheet: View {
    @Environment(\.dismiss) private var dismiss
    let items: [ImportLogItem]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Historia pominiętych rekordów")
                .font(.title2.bold())
            if items.isEmpty {
                ContentUnavailableView("Brak błędów importu", systemImage: "checkmark.shield")
            } else {
                List(items) { item in
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Linia \(item.lineNumber) · \(item.title)")
                            .foregroundStyle(.red)
                        Text(item.message).font(.caption)
                        Text("\(AnimeDate.display(item.createdAt)) · \(item.createdAt.formatted(date: .omitted, time: .shortened))")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            HStack { Spacer(); Button("Zamknij") { dismiss() } }
        }
        .padding(20)
        .frame(width: 600, height: 430)
    }
}
