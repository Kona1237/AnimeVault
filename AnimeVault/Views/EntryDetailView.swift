import SwiftUI
import AppKit

struct EntryDetailView: View {
    @Bindable var entry: AnimeEntry
    let titleStyle: TitleDisplayStyle

    private var displayedTitle: String {
        entry.title(for: titleStyle)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                header
                GroupBox("Postęp i ocena") {
                    VStack(alignment: .leading, spacing: 14) {
                        Picker("Status", selection: statusBinding) {
                            ForEach(MALStatus.allCases) { status in
                                Text(status.rawValue).tag(status.rawValue)
                            }
                        }
                        HStack {
                            Stepper("Obejrzane: \(entry.watchedEpisodes)", value: watchedBinding, in: 0...episodeUpperBound)
                            Spacer()
                            Text(entry.totalEpisodes > 0 ? "z \(entry.totalEpisodes) odcinków" : "liczba odcinków nieznana")
                                .foregroundStyle(.secondary)
                        }
                        ScoreEditor(entry: entry)
                    }
                    .padding(.top, 4)
                }

                GroupBox("Dane MAL") {
                    Grid(alignment: .leading, horizontalSpacing: 14, verticalSpacing: 12) {
                        GridRow {
                            Text("MAL ID").foregroundStyle(.secondary)
                            if let malID = entry.malID {
                                Text("\(malID)")
                            } else {
                                Label("Brak — wpis zostanie pominięty w eksporcie", systemImage: "exclamationmark.triangle.fill")
                                    .foregroundStyle(.red)
                            }
                        }
                        GridRow {
                            Text("Start").foregroundStyle(.secondary)
                            TextField("YYYY-MM-DD", text: dateBinding(\.startDate))
                                .textFieldStyle(.roundedBorder)
                        }
                        GridRow {
                            Text("Koniec").foregroundStyle(.secondary)
                            TextField("YYYY-MM-DD", text: dateBinding(\.finishDate))
                                .textFieldStyle(.roundedBorder)
                        }
                        GridRow {
                            Text("Tagi MAL").foregroundStyle(.secondary)
                            TextField("np. ulubione, polecone", text: textBinding(\.tags))
                                .textFieldStyle(.roundedBorder)
                        }
                    }
                    .padding(.top, 4)
                    Text("Puste albo nieprawidłowe daty są eksportowane jako 0000-00-00.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                GroupBox("Komentarz") {
                    TextEditor(text: textBinding(\.comments))
                        .font(.body)
                        .frame(minHeight: 110)
                        .padding(4)
                }

                if !entry.synopsis.isEmpty {
                    GroupBox("Opis") {
                        Text(entry.synopsis)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.top, 4)
                    }
                }
            }
            .padding(20)
            .textSelection(.enabled)
        }
        .navigationTitle(displayedTitle)
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 14) {
            cover
                .frame(maxWidth: .infinity)
                .frame(height: 300)
                .clipShape(RoundedRectangle(cornerRadius: 14))
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .top) {
                    Text(displayedTitle).font(.title2.bold()).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 8)
                    Button { copyTitle(displayedTitle) } label: { Image(systemName: "doc.on.doc") }
                        .buttonStyle(.borderless).help("Kopiuj aktualnie wyświetlany tytuł")
                }
                if !entry.romajiTitle.isEmpty, entry.romajiTitle != displayedTitle {
                    Text(entry.romajiTitle).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                if !entry.japaneseTitle.isEmpty, entry.japaneseTitle != displayedTitle {
                    Text(entry.japaneseTitle).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                if !entry.genreItems.isEmpty {
                    Text(entry.genreItems.joined(separator: " · "))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                HStack(spacing: 10) {
                    Label(entry.mediaType.isEmpty ? "Nieznany typ" : entry.mediaType, systemImage: "film")
                    if let releaseDate = entry.releaseDateDisplay {
                        Label(releaseDate, systemImage: "calendar")
                    } else if entry.year > 0 {
                        Label(String(entry.year), systemImage: "calendar")
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                .font(.caption)
                .foregroundStyle(.secondary)
                if !entry.studio.isEmpty {
                    Label(entry.studio, systemImage: "building.2")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if entry.needsMALExport {
                    Label("Zmiany oczekują na eksport MAL", systemImage: "arrow.up.doc")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.tint)
                }
            }
        }
    }

    @ViewBuilder
    private var cover: some View {
        if let url = URL(string: entry.coverImageURL), !entry.coverImageURL.isEmpty {
            AsyncImage(url: url) { image in
                image.resizable().scaledToFit()
            } placeholder: {
                Rectangle().fill(.quaternary).overlay { ProgressView() }
            }
        } else {
            Rectangle().fill(.quaternary).overlay { Image(systemName: "sparkles.tv").font(.largeTitle) }
        }
    }

    private var episodeUpperBound: Int {
        max(entry.totalEpisodes, max(entry.watchedEpisodes, 1))
    }

    private var statusBinding: Binding<String> {
        Binding(
            get: { entry.status },
            set: { value in
                entry.setStatus(MALStatus(rawValue: value) ?? .planToWatch)
            }
        )
    }

    private var watchedBinding: Binding<Int> {
        Binding(
            get: { entry.watchedEpisodes },
            set: { value in
                entry.watchedEpisodes = min(max(value, 0), episodeUpperBound)
                entry.markEdited()
            }
        )
    }

    private func textBinding(_ keyPath: ReferenceWritableKeyPath<AnimeEntry, String>) -> Binding<String> {
        Binding(
            get: { entry[keyPath: keyPath] },
            set: { value in
                entry[keyPath: keyPath] = value
                entry.markEdited()
            }
        )
    }

    private func dateBinding(_ keyPath: ReferenceWritableKeyPath<AnimeEntry, String>) -> Binding<String> {
        textBinding(keyPath)
    }

    private func copyTitle(_ title: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(title, forType: .string)
    }
}

struct ScoreEditor: View {
    @Bindable var entry: AnimeEntry
    @State private var typedScore = ""
    @State private var validationMessage = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Picker("Ocena", selection: pickerBinding) {
                    Text("Brak oceny").tag(0)
                    ForEach(1...10, id: \.self) { score in
                        Text("\(score)").tag(score)
                    }
                }
                .frame(width: 180)
                TextField("1–10", text: $typedScore)
                    .textFieldStyle(.roundedBorder)
                    .frame(width: 72)
                    .accessibilityLabel("Ocena wpisywana ręcznie")
                Text("Wpisz 1–10")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if !validationMessage.isEmpty {
                Text(validationMessage)
                    .font(.caption)
                    .foregroundStyle(.red)
            }
        }
        .onAppear { syncFromModel() }
        .onChange(of: entry.score) { _, _ in syncFromModel() }
        .onChange(of: typedScore) { _, value in validateAndApply(value) }
    }

    private var pickerBinding: Binding<Int> {
        Binding(
            get: { entry.score },
            set: { value in
                entry.score = min(max(value, 0), 10)
                entry.markEdited()
                validationMessage = ""
            }
        )
    }

    private func syncFromModel() {
        typedScore = entry.score == 0 ? "" : String(entry.score)
        validationMessage = ""
    }

    private func validateAndApply(_ value: String) {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            if entry.score != 0 {
                entry.score = 0
                entry.markEdited()
            }
            validationMessage = ""
            return
        }
        guard let score = Int(trimmed), (1...10).contains(score) else {
            validationMessage = "Ocena musi być liczbą od 1 do 10."
            return
        }
        if entry.score != score {
            entry.score = score
            entry.markEdited()
        }
        validationMessage = ""
    }
}
