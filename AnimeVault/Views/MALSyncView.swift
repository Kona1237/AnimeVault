import SwiftUI
import SwiftData

struct MALSyncView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Query(sort: \AnimeEntry.title) private var entries: [AnimeEntry]
    @Query(sort: \MALSyncRun.startedAt, order: .reverse) private var runs: [MALSyncRun]
    @Query(sort: \MALSyncLogItem.createdAt, order: .reverse) private var logs: [MALSyncLogItem]
    @StateObject private var oauth = MALOAuthCoordinator()
    @State private var clientID = ""
    @State private var clientSecret = ""
    @State private var redirectURI = "animevault://oauth/mal"
    @State private var connected = false
    @State private var busy = false
    @State private var message = ""
    @State private var plan: MALSyncPlan?
    @State private var uploadIDs = Set<UUID>()
    @State private var additionIDs = Set<Int>()
    @State private var backups: [URL] = []
    @State private var backupToRestore: URL?

    var body: some View {
        NavigationStack {
            Form {
                Section("Zasada bezpieczeństwa") {
                    Label("AnimeVault pozostaje bazą główną", systemImage: "shield.checkered")
                    Text("MAL nie usuwa i nie zmienia istniejących lokalnych ocen, statusów ani postępu. Z MAL można dodać tylko brakujące anime i jego status. Wysyłane są wyłącznie status, ocena i liczba obejrzanych odcinków.")
                        .font(.callout).foregroundStyle(.secondary)
                }
                Section("Połączenie OAuth2 / PKCE") {
                    TextField("MAL Client ID", text: $clientID)
                    SecureField("Client secret — zostaw pusty dla klienta publicznego", text: $clientSecret)
                    TextField("Redirect URI z konfiguracji MAL", text: $redirectURI)
                    HStack {
                        Button("Zapisz konfigurację") { saveCredentials() }
                        Button(connected ? "Połącz ponownie" : "Połącz konto MAL") { connect() }
                            .disabled(busy || clientID.trimmingCharacters(in: .whitespaces).isEmpty || redirectURI.isEmpty)
                        if connected {
                            Button("Rozłącz", role: .destructive) { disconnect() }
                            Label("Połączono", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                        }
                    }
                }
                Section("1. Przygotuj plan") {
                    Text("Aplikacja pobierze listę MAL i utworzy kopię lokalnej biblioteki oraz stanu MAL. Ten krok niczego nie wysyła.")
                        .font(.callout).foregroundStyle(.secondary)
                    Button("Sprawdź zmiany i utwórz backup") { prepare() }
                        .disabled(busy || !connected)
                }
                if let plan {
                    Section("2. Wyślij AnimeVault → MAL (\(plan.uploads.count))") {
                        if plan.uploads.isEmpty { Text("Brak lokalnych zmian do wysłania.").foregroundStyle(.secondary) }
                        ForEach(plan.uploads) { item in
                            Toggle(isOn: binding(for: item.localID, in: $uploadIDs)) {
                                VStack(alignment: .leading) {
                                    Text(item.title)
                                    Text(item.localDescription).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                    Section("3. Dodaj brakujące MAL → AnimeVault (\(plan.additions.count))") {
                        Text("Domyślnie nic nie jest zaznaczone. Dla wybranych pozycji zostanie skopiowany tylko status; ocena i postęp pozostaną zerowe.")
                            .font(.caption).foregroundStyle(.secondary)
                        ForEach(plan.additions) { item in
                            Toggle(isOn: binding(for: item.malID, in: $additionIDs)) {
                                Text("\(item.title) · \(item.status)")
                            }
                        }
                    }
                    Section("Różnice zignorowane (\(plan.differences.count))") {
                        Text("Te wartości MAL nie nadpiszą AnimeVault.").font(.caption).foregroundStyle(.secondary)
                        ForEach(plan.differences) { item in
                            DisclosureGroup(item.title) {
                                Text("AnimeVault: \(item.local)")
                                Text("MAL: \(item.remote)")
                            }
                        }
                    }
                    Section("4. Zatwierdź") {
                        Button("Wykonaj zaznaczone operacje") { execute() }
                            .disabled(busy || (uploadIDs.isEmpty && additionIDs.isEmpty))
                        Text("Backup przed synchronizacją: \(plan.backupURL.path)").font(.caption).textSelection(.enabled)
                    }
                }
                Section("Kopie zapasowe") {
                    ForEach(backups, id: \.path) { url in
                        HStack {
                            VStack(alignment: .leading) {
                                Text(url.lastPathComponent)
                                Text(url.path).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                            Spacer()
                            Button("Przywróć…") { backupToRestore = url }
                        }
                    }
                }
                Section("Historia synchronizacji") {
                    ForEach(runs.prefix(10)) { run in
                        Text("\(run.startedAt.formatted()) · \(run.status) · wysłano \(run.uploadedCount), dodano \(run.importedCount), błędy \(run.failedCount)")
                    }
                    ForEach(logs.prefix(20)) { log in
                        DisclosureGroup("\(log.actor): \(log.title)") {
                            Text(log.action)
                            if !log.message.isEmpty { Text(log.message).foregroundStyle(log.result == "error" ? .red : .secondary) }
                        }
                    }
                }
                if !message.isEmpty { Section { Text(message).foregroundStyle(message.hasPrefix("Błąd") ? .red : .secondary) } }
            }
            .formStyle(.grouped)
            .navigationTitle("Synchronizacja MyAnimeList")
            .toolbar { Button("Zamknij") { dismiss() } }
        }
        .frame(minWidth: 760, minHeight: 720)
        .onAppear { loadState() }
        .alert("Przywrócić tę kopię?", isPresented: Binding(get: { backupToRestore != nil }, set: { if !$0 { backupToRestore = nil } })) {
            Button("Anuluj", role: .cancel) { backupToRestore = nil }
            Button("Przywróć", role: .destructive) { restoreSelectedBackup() }
        } message: { Text("Najpierw automatycznie powstanie dodatkowa kopia BeforeRestore. Bieżąca biblioteka zostanie zastąpiona zawartością snapshotu.") }
    }

    private func binding<T: Hashable>(for value: T, in set: Binding<Set<T>>) -> Binding<Bool> {
        Binding(get: { set.wrappedValue.contains(value) }, set: { enabled in
            if enabled { set.wrappedValue.insert(value) } else { set.wrappedValue.remove(value) }
        })
    }

    private func loadState() {
        if let saved = try? MALSecureStore.loadCredentials() { clientID = saved.clientID; clientSecret = saved.clientSecret; redirectURI = saved.redirectURI }
        connected = (try? MALSecureStore.loadToken()) != nil
        backups = MALBackupService.availableBackups()
    }

    private func saveCredentials() {
        do { try MALSecureStore.saveCredentials(.init(clientID: clientID.trimmingCharacters(in: .whitespacesAndNewlines), clientSecret: clientSecret, redirectURI: redirectURI.trimmingCharacters(in: .whitespacesAndNewlines))); message = "Konfiguracja została bezpiecznie zapisana w Keychain." }
        catch { message = "Błąd: \(error.localizedDescription)" }
    }

    private func connect() {
        saveCredentials(); busy = true
        Task { @MainActor in
            defer { busy = false }
            do { try await oauth.signIn(); connected = true; message = "Konto MAL zostało połączone." }
            catch { message = "Błąd: \(error.localizedDescription)" }
        }
    }

    private func disconnect() {
        Task { @MainActor in
            do { try await MALUserAPIClient.shared.disconnect(); connected = false; plan = nil; message = "Usunięto token MAL z Keychain." }
            catch { message = "Błąd: \(error.localizedDescription)" }
        }
    }

    private func prepare() {
        busy = true; message = "Pobieranie listy MAL i tworzenie backupu…"
        Task { @MainActor in
            defer { busy = false }
            do {
                let value = try await MALSyncEngine().prepare(entries: entries)
                plan = value; uploadIDs = Set(value.uploads.map(\.localID)); additionIDs = []
                backups = MALBackupService.availableBackups()
                message = "Plan gotowy. Sprawdź zaznaczenia przed zatwierdzeniem."
            } catch { message = "Błąd: \(error.localizedDescription)" }
        }
    }

    private func execute() {
        guard let plan else { return }; busy = true
        Task { @MainActor in
            let run = await MALSyncEngine().execute(plan: plan, uploadIDs: uploadIDs, additionIDs: additionIDs, context: modelContext)
            busy = false; self.plan = nil; uploadIDs = []; additionIDs = []
            message = "Zakończono: wysłano \(run.uploadedCount), dodano \(run.importedCount), błędy \(run.failedCount)."
            backups = MALBackupService.availableBackups()
        }
    }

    private func restoreSelectedBackup() {
        guard let url = backupToRestore else { return }
        do { try MALBackupService.restoreBackup(at: url, context: modelContext); message = "Przywrócono backup \(url.lastPathComponent)."; backups = MALBackupService.availableBackups() }
        catch { message = "Błąd: \(error.localizedDescription)" }
        backupToRestore = nil
    }
}
