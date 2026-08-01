import SwiftUI
import SwiftData
import Foundation

/// Owns an explicit, local-only SQLite location. Keeping the database out of the
/// default configuration avoids accidental CloudKit setup and gives recovery code a
/// known file to back up if a prior development schema/store is incompatible.
private enum AnimeVaultPersistence {
    static let schema = Schema([
        AnimeEntry.self,
        ImportLogItem.self,
        MALSyncRun.self,
        MALSyncLogItem.self,
        CalendarAiringCache.self
    ])

    static func makeContainer() -> ModelContainer {
        do {
            let storeURL = try databaseURL()
            do {
                return try makeContainer(storeURL: storeURL)
            } catch {
                // Never replace a real library with an apparently valid empty store.
                // Preserve a copy for diagnosis and stop with an actionable path.
                let backupURL = try backupFailedStore(at: storeURL)
                fatalError("Nie udało się otworzyć lokalnej bazy SQLite. AnimeVault NIE utworzył pustej biblioteki. Kopia bazy: \(backupURL.path). Błąd: \(error)")
            }
        } catch {
            fatalError("Nie udało się przygotować lokalnej bazy SQLite: \(error)")
        }
    }

    private static func makeContainer(storeURL: URL) throws -> ModelContainer {
        let configuration = ModelConfiguration(
            schema: schema,
            url: storeURL,
            cloudKitDatabase: .none
        )
        return try ModelContainer(for: schema, configurations: [configuration])
    }

    private static func databaseURL() throws -> URL {
        let fileManager = FileManager.default
        let appSupport = try fileManager.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        )
        let directory = appSupport.appendingPathComponent("AnimeVault", isDirectory: true)
        try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appendingPathComponent("AnimeVault.sqlite")
    }

    @discardableResult
    private static func backupFailedStore(at storeURL: URL) throws -> URL {
        let fileManager = FileManager.default
        let stamp = ISO8601DateFormatter().string(from: Date()).replacingOccurrences(of: ":", with: "-")
        let backupDirectory = storeURL
            .deletingLastPathComponent()
            .appendingPathComponent("Backups", isDirectory: true)
            .appendingPathComponent("SwiftData-\(stamp)", isDirectory: true)
        try fileManager.createDirectory(at: backupDirectory, withIntermediateDirectories: true)

        let sidecars = [
            storeURL,
            URL(fileURLWithPath: storeURL.path + "-shm"),
            URL(fileURLWithPath: storeURL.path + "-wal")
        ]
        for source in sidecars where fileManager.fileExists(atPath: source.path) {
            try fileManager.copyItem(at: source, to: backupDirectory.appendingPathComponent(source.lastPathComponent))
        }
        return backupDirectory
    }
}

@main
struct AnimeVaultApp: App {
    private let modelContainer = AnimeVaultPersistence.makeContainer()

    var body: some Scene {
        WindowGroup {
            LibraryView()
                .frame(minWidth: 1_060, minHeight: 680)
        }
        .modelContainer(modelContainer)
    }
}
