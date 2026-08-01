# AnimeVault

AnimeVault is a native macOS application for managing a personal anime library locally. It uses SwiftUI and SwiftData backed by SQLite, and does not require third-party packages.

The library is local-only (CloudKit is disabled) and is stored at `~/Library/Application Support/AnimeVault/AnimeVault.sqlite`. If the store is incompatible or damaged, AnimeVault preserves a diagnostic copy before stopping instead of silently replacing the library with an empty database.

## Requirements

- macOS 14 Sonoma or later
- Xcode 15 or later

## Run the project

1. Open `AnimeVault.xcodeproj` in Xcode.
2. Select the **AnimeVault** scheme and **My Mac**.
3. Press `⌘R`.

Alternatively, run from the project directory:

```sh
xcodebuild -project AnimeVault.xcodeproj -scheme AnimeVault -configuration Debug build
```

Before signing or distributing the app, replace the example bundle identifier `com.example.AnimeVault` with a unique identifier and select your Apple development team in the target settings. More publication guidance is available in [`PUBLIKACJA.md`](PUBLIKACJA.md).

## Main features

- **MAL XML import** accepts the native MyAnimeList XML format. An invalid root or missing `<anime>` entries aborts the import; an invalid `series_animedb_id` skips only that record and produces a red report with its line and title. After import, catalog metadata is fetched in batches using the MAL ID, with AniList and Jikan fallback.
- **Add anime** searches AniList, Jikan, and Kitsu in sequence. Titles, artwork, synopsis, type, episode count, genres, themes, season, year, and studio are stored locally when supplied by the source. Entries without a confirmed MAL ID are clearly marked.
- **MAL export** creates UTF-8 XML compatible with the MAL import page. It can export only locally changed entries or the entire library, and every exported record uses `update_on_import=1`.
- The detail inspector provides a rating picker and a manual numeric field. Both controls stay synchronized and values outside 1–10 are rejected.
- The title menu copies the displayed, English, or Romaji title. The library toolbar can copy all titles currently visible through the active filter.
- The library supports status, genre, and exact-score filters (including unrated entries), plus ascending and descending score sorting. The global **Titles** switch selects English or Romaji names for display, copying, and sorting.
- The default library view is a collapsible list: cover art appears on the left and the title, score, and genres share one row. Expanding an entry reveals the synopsis, studio, release date, and additional metadata. **Quick rating** shows only the artwork, title, current score, and synchronized rating controls.
- **Calendar** reads the exact next episode number and airing time from AniList for library entries marked `Watching`, groups airings by day, and provides a quick action to mark released episodes watched. Progress changes are marked for MAL export.
- Calendar requests are batched for larger libraries and preserve partial results when AniList rejects one request. HTTP, GraphQL, and decoding details are surfaced in the error message.
- **Add anime** supports selecting multiple search results with checkboxes and saving them in one operation; after a single add, the sheet remains open.
- The full description appears in a native right-hand inspector. **Hide description / Show description** frees space for the calendar and seasonal catalog.
- **Seasonal anime** provides expandable catalogs for three consecutive years. AniList supplies posters, titles, official release dates, type, episode count, genres, and synopsis. A catalog item can be added directly as `Dropped` or with another status.
- Catalog dates are stored as `YYYY-MM-DD` and displayed in a stable English format such as `Apr 12, 2026`.

## Safe two-way MyAnimeList synchronization

The **Synchronize MAL** button opens a controlled, four-step process. AnimeVault remains the authoritative local database:

1. Enter the MAL Client ID and the exact redirect URI `animevault://oauth/mal`, then connect through OAuth2/PKCE. Access and refresh tokens, together with any client secret, are stored in the macOS Keychain rather than in settings or SQLite.
2. Choose **Check changes and create backup**. The app only reads MAL, then writes a local JSON snapshot, XML export, and remote-state snapshot. Nothing is changed on MAL at this stage.
3. Review the plan. Local edits are marked for upload. Anime that exists only on MAL is not selected by default. Differences for entries already present locally are displayed but ignored.
4. Choose **Execute selected operations**. AnimeVault sends only status, score, and watched episode count to MAL. An entry that exists only on MAL can be added only after explicit selection; the imported status is copied while local score and progress start at zero.

Every operation receives its own success or failure log. Requests run sequentially, retrying 429 and 5xx responses; a 401 response triggers one token refresh. A logical library backup is created daily at launch, with additional snapshots before synchronization and restoration.

Application backups are stored in `~/Library/Application Support/AnimeVault/Backups/LibrarySnapshots/`. Before replacing the active library, the app automatically creates a `BeforeRestore` copy.

### Register the app with MAL

1. Open the [MAL API client configuration](https://myanimelist.net/apiconfig) and create a client for private use.
2. Set the redirect URI exactly to `animevault://oauth/mal`. The `animevault` URL scheme is registered in the project's `Info.plist`.
3. Enter the Client ID in the synchronization panel. Leave Client Secret empty if MAL permits a public desktop client to exchange the authorization code with PKCE. A secret entered into the app is safer in Keychain than in source code, but a desktop binary cannot guarantee that a secret can never be extracted. If MAL requires a secret and stronger protection is needed, move token exchange to a small backend.
4. Connect the account and run **Check changes** first. Review the plan and backup before approving the first upload.

The final token exchange and write operations cannot be tested without a real MAL Client ID, a matching redirect URI, and account consent. The app never synchronizes in the background and never sends list data without an explicit user action.

## Anime catalog integration

The integration layer lives in `AnimeVault/Services/AnimeAPI/` and is separated by responsibility:

```text
AnimeAPI/
├── UnifiedAnime.swift             # shared Codable response model
├── AnimeProvider.swift            # provider protocol
├── AnimeProviderService.swift     # registry, aggregation, and deduplication
├── HTTPClient.swift               # timeout, retry/backoff, and TTL cache
├── AnimeAPIConfiguration.swift    # environment configuration
├── AnimeAPIError.swift             # typed errors
├── MALProvider.swift               # official MAL REST v2
├── MALOAuthPKCE.swift              # OAuth2/PKCE helper
├── AniListProvider.swift           # public GraphQL
├── JikanProvider.swift             # public REST v4
└── KitsuProvider.swift             # public JSON:API
```

`UnifiedAnime` provides one contract: `id`, `source` (`mal`, `anilist`, `jikan`, or `kitsu`), titles, synopsis, episodes, status, score, genres, artwork, banner, URL, dates, studios, and source material. It also retains `malID`, type, Romaji title, themes, and year for the UI and MAL export.

### Environment configuration

In Xcode, open **Product → Scheme → Edit Scheme → Run → Arguments** and add only the values you need:

```text
MAL_CLIENT_ID=
MAL_CLIENT_SECRET=
MAL_REDIRECT_URI=
ANILIST_CLIENT_ID=
ANILIST_CLIENT_SECRET=
KITSU_CLIENT_ID=
KITSU_CLIENT_SECRET=
```

Public catalog reads from AniList, Jikan, and Kitsu work without login. The official MAL catalog requires `MAL_CLIENT_ID`. Do not compile `MAL_CLIENT_SECRET` into a production desktop binary; `MALOAuthPKCE` prepares the OAuth/PKCE flow for a safer exchange.

### Swift usage

```swift
let service = AnimeProviderService.shared

let results = try await service.searchAnime(query: "naruto", source: .anilist, limit: 10)
let details = try await service.getAnimeDetails(id: "20", source: .anilist)

// Concurrent search across the configured sources. A failed source is reported
// in `failures`; results from the remaining sources are retained.
let aggregate = await service.aggregateSearch(query: "naruto", limit: 10)
print(aggregate.anime)
print(aggregate.failures)
```

All adapters map their responses to the same shape:

```json
{
  "id": "20",
  "source": "anilist",
  "title": "Naruto",
  "titleEnglish": "Naruto",
  "titleJapanese": "NARUTO -ナルト-",
  "episodes": 220,
  "score": 7.9,
  "genres": ["Action", "Adventure"],
  "image": "https://...",
  "studios": ["Studio Pierrot"]
}
```

`AnimeHTTPClient` uses a 20-second timeout, stores catalog responses in an in-memory TTL cache (120 seconds by default), and retries 429 and 5xx responses with exponential backoff and `Retry-After` support. 404, authorization, rate-limit, timeout, decoding, and availability failures are returned as `AnimeAPIError` values.

### Optional backend endpoint

The macOS app does not expose HTTP routes, but the same service can be used from a Vapor target. A minimal `GET /api/anime/search?q=naruto&source=anilist` route looks like this:

```swift
import Vapor

struct AnimeSearchQuery: Content {
    let q: String
    let source: AnimeSource?
}

func routes(_ app: Application) throws {
    let service = AnimeProviderService.shared
    app.get("api", "anime", "search") { request async throws -> [UnifiedAnime] in
        let query = try request.query.decode(AnimeSearchQuery.self)
        if let source = query.source {
            return try await service.searchAnime(query: query.q, source: source)
        }
        return await service.aggregateSearch(query: query.q).anime
    }
}
```

## Architectural decisions

- **MAL** is the official source and the right choice for authenticated user lists.
- **AniList** is the most flexible source for public GraphQL catalog queries.
- **Jikan** provides a simple public REST interface, but it is unofficial and read-only.
- **Kitsu** provides a useful additional catalog in JSON:API format.
- Providers map their own DTOs to `UnifiedAnime`, while shared timeout, retry, cache, and error behavior remains in `AnimeHTTPClient`.

To add another source, implement `AnimeProvider`, map its DTOs to `UnifiedAnime`, and register the provider in `AnimeProviderService`. Search, aggregation, retry, and deduplication then remain unchanged.

## Security and public releases

The repository must not contain a personal SQLite database, backups, Keychain data, OAuth tokens, Client Secrets, signing certificates, or `.env` files. User-specific synchronization credentials belong in the local macOS Keychain. For distribution to other Macs, build with **Release**, sign with **Developer ID Application**, and notarize with Apple. An unsigned archive may be blocked by Gatekeeper.
