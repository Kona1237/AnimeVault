# AnimeVault for Android

Native Compose client for Android 8.0 and newer. The Mac mini Hub produces the library, up to three pages of 20 recommendations, Polish descriptions, and trailer links. The phone browses the last verified snapshot offline, shows airing dates when available, and records opinions, scores, status changes, and episode progress locally.

## Build and test

Install JDK 21, Android SDK Platform 35, and Android SDK Build Tools 35.0.0. Set `ANDROID_HOME` to that SDK or supply `sdk.dir` in an untracked `local.properties`. From this directory run:

```sh
./gradlew test
./gradlew :app:assembleDebug :app:lintDebug
```

The JVM tests use synthetic data, the shared AVS1 reference vector, and a loopback Hub. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

The default APK supports all four bundled native ABIs. Pass `-PanimeVaultAbi=arm64-v8a` to build an APK for ARM64 phones or emulators. That build uses the same output path as the universal build. Release builds enable R8 and resource shrinking.

The Rust Hub loopback test needs `rust/animevault_core` and `rust/animevault_hub` next to `android/`. JUnit reports it as skipped when either crate is absent.

## Package map

Packages below are relative to `app/src/main/java/pl/jankonkol/animevault/`.

| Area | Files |
| --- | --- |
| Hub and offline storage | `data/HubBundleModels.kt`, `data/MacHubPayload.kt`, `data/LocalVaultRepository.kt`, `data/HubSyncClient.kt` |
| Profile and browsing logic | `data/AnimeProfileModels.kt` for ranked tags and ten Polish DNA dimensions, `data/LibrarySearchEngine.kt` for indexing and facet counts, `data/CompletedEpisodes.kt` for completion and progress rules |
| Compose screens | `ui/AnimeVaultScreen.kt` owns navigation and Library state. `ui/LibraryScreen.kt` and `ui/FilterPicker.kt` render search and filtering. `ui/AnimeDetailSheet.kt` renders the profile and edit controls. `ui/VaultCards.kt` contains shared lists, cards, badges, and empty states. |
| Calendar and seasons | `ui/CalendarScreen.kt`, `ui/SeasonsScreen.kt`, `data/Seasons.kt` and `data/SeasonSelectionStore.kt`. The current and next two quarters use optional Mac `seasonalCatalogs` (year, winter/spring/summer/fall, ordered anime). The exact year and season persist in SharedPreferences. Older snapshots show library entries only. |
| Recommendations and glossary | `ui/RecommendationsScreen.kt`, `data/ForYou.kt` for the two recommendation modes, and `data/TagGlossary.kt` for Polish chip explanations |
| Verification | Matching profile, browsing, search and completion JVM tests live under `app/src/test/java/pl/jankonkol/animevault/`. |

Library search accepts Polish diacritics and unaccented input. Each facet count reflects the query and the other selected facets. Eight DNA presets use the same categorical and 0–3 rules as the macOS library. The detail sheet copies the displayed title and provides episode controls. Ratings opens with unrated anime sorted by displayed title A–Z.

## Public catalog and cover requests

Library text filtering runs locally. The library defaults to the latest modification, including pending edits. The plus button next to Settings opens a multi-select catalog that keeps selections across queries. A single atomic save queues each new entry separately. The calendar shows the previous, current and next Monday–Sunday weeks, initially scrolled to today.

Catalog search uses AniList and then Jikan on empty results or errors. A local title alias can correct a query before transmission. Longer searches with no matches may retry one normalized keyword on AniList. Alien Stage (ALNST) uses MAL 55255. Up to 10 queries separated by newlines or semicolons (optionally commas) run individually. During outages, exact titles and synonyms can be matched against the local MAL index. The index is derived from [Anime Offline Database 2026-49](https://github.com/cedya77/anime-offline-database/tree/2026-49), distributed under [ODbL 1.0 and DbCL 1.0](https://github.com/cedya77/anime-offline-database/blob/2026-49/LICENSE). Regenerate it with `python3 build_catalog.py /path/to/aod.json.gz`. Displaying a missing or failed cover can also trigger a lookup by numeric MyAnimeList ID through these providers. The lookup excludes the title and failed URL. These requests use clients separate from Hub sync and carry no Hub credentials.

Cover downloads expose the image path and query string to the image host. The app allows HTTPS on port 443 only, with no redirects, for these exact hosts:

- `cdn.myanimelist.net`, `myanimelist.cdn-dena.com`, `s4.anilist.co`
- `img1.ak.crunchyroll.com`, `media.kitsu.io`, `kitsu.io`, `image.tmdb.org`

Legacy HTTP and scheme-relative links on these hosts are upgraded locally to HTTPS before use. If no permitted cover can be resolved, the card keeps its placeholder.

## Pair with the Hub

In **Sync**, enter the trusted Hub HTTPS origin, the client Bearer token and the existing 32-byte vault key as 64 hex characters. Android Keystore encrypts the saved pairing. Android uses platform TLS certificate and hostname validation, and disables HTTP, redirects and proxies for Hub requests. The app binds to the vault key and Hub device ID after verifying the first bundle.

### Migrate a Tailscale HTTP pairing

The 0.4.0 deployment binds the previous host and port in `animeVaultLegacyOrigin` and the verified Tailscale DNS name in `animeVaultSecureHubHost` in local.properties. Use the same values for `AV_LEGACY_ORIGIN` and `AV_SECURE_HUB_HOST` in the signing xcconfig. Do not include schemes. Both fields are deployment identifiers embedded in the binary. Never put tokens or vault keys in them.

Keep the Rust Hub on literal loopback with a separate mode-0600 publisher file and `--require-publisher-token`. Tailscale Serve terminates HTTPS on 443. Preserve the old tailnet route until the last legacy client has the signed package. Validate the migrated client and its first successful pull, then retire only the legacy 8742 forwarding rule. Coordinate any token rotation across paired devices. Keep the vault key and pending changes intact. Unmatched HTTP origins are blocked.

For the split checkout, export `ANIMEVAULT_RUST_ROOT="$HOME/AnimeVaultLocal"` before Gradle tests to include the Rust loopback integration.

The client reads `GET /v1/health` and `GET /v1/bundle` and queues encrypted deltas for `POST /v1/delta`. It reuses the ETag of the last verified bundle and can resume an interrupted transfer using a strong ETag and `If-Range`. Hubs without these headers fall back to a full GET. The Sync tab shows bundle transfer statistics. Repeated unsent edits to the same title coalesce. A batch that is already reserved for upload keeps its original bytes for retries. WorkManager retries when Android reports connectivity and refreshes the Hub periodically. If an upload conflicts after a lost response, the client uses `GET /v1/deltas` to confirm that the Hub stored the exact envelope before clearing its queue entry. An acknowledged edit remains visible until a Hub snapshot reports its client sequence. Legacy snapshots without receipts use value comparison.

The client also fetches `GET /v1/avk` for the optional authenticated knowledge pack. It keeps enrichment in `filesDir/knowledge-pack.json` and overlays profiles by MAL ID in memory. An ETag hit downloads zero bytes. An unpublished pack leaves the existing cache available.

## Payload contract

Android sends AVS1 v2 envelopes and accepts legacy v1 bundles. The app reads both the macOS Hub payload and the Android JSON format below. The macOS publisher currently omits airing events. The calendar groups `airingSchedule` in the phone's time zone into seven-day windows starting 7 days before today, today, and 7 days after today. The current window opens by default.

| Payload | Fields |
| --- | --- |
| Hub bundle | `libraryEntries`, `recommendations`, `tastePatternsSummary`, `feedbackSignals`, `airingSchedule`, optional `appliedClientSequences` and `backlogRecommendations` (up to 20), optional `backlogReserve` (up to 40 more in Hub order) |
| Library entry | `id`, `title`, `status`, optional `malId`, `episodesWatched`, `totalEpisodes`, `score`, `synopsisPl`, `trailerUrl`, `coverUrl`, `alternateTitles`, `year`, `genres`, `lastModified`, `season`, `tags` (`name` and `rank`), `dna` (three categories and seven scores from 0 to 3), `aiSummary`, `studio`, `country`, `notes` |
| Backlog recommendation | A ranked reference with `animeId`, `malId` or `title`. The client preserves array order and ranks eligible unlisted entries locally. |
| Recommendation | `id`, `title`, `matchPercent` from 0 to 100, optional `summaryPl`, `trailerUrl`, `coverUrl`, `malId`, `year`, `genres`, `totalEpisodes` |
| Airing entry | `animeId`, `title`, `episode`, `airsAt` in Unix seconds, optional `malId`, `coverUrl`, `year`, `genres`, `synopsisPl`, `trailerUrl` |
| Client delta | `libraryMutations`, `feedbackSignals`, optional `libraryAdditions` and `fieldPatches` |
| Library mutation | `animeId` plus optional absolute `episodesWatched`, `score` (0 clears the rating), `comments`, and `status`. `allowEpisodeDecrease` marks an explicit progress correction. |
| Field patch | `uuid`, optional `malID`, edit-time `editedAt` in Unix seconds, `baseHubSequence` and the changed fields. Progress uses `watchedEpisodes`. |
| Feedback signal | `malId`, `title`, `sentiment` (`like` or `dislike`), and optional `reason`, `note`, `viewingExperience`, `recommendationReason`, `suppressed` and `deleted` |

A library entry or knowledge profile can contain optional `romanceDynamic` and `romanceDynamicSummaryPL` strings. The supported dynamics are `confirmed_single_lead`, `open_love_triangle`, `true_harem`, and `single_couple`. Choosing multiple dynamics matches any selected type. Other active facets still constrain the result.

Status values are `watching`, `upcoming`, legacy `planned`, `completed`, `interested`, `onHold`, and `dropped`. The app uses the Rust recommendation engine's camelCase feedback reason names.

Selecting `completed` fills a known positive episode total. Reaching that total with +1 completes watching, planned, interested and on-hold entries. The status and absolute progress travel in the same mutation.

## Updates from the Hub

Start a check or download from **Sync**. Each Android check fetches a fresh AVU1 envelope by HTTPS. The app verifies the pinned Ed25519 signature, publication time and expiry. Set the release pin with `ANIMEVAULT_UPDATE_PUBLIC_KEY_HEX` or `animeVaultUpdatePublicKeyHex` when building for a distinct test deployment. An empty pin is a build error.

The signed `artifacts.androidApk` object requires `filename` (`AnimeVault-android.apk`), `bytes` (1 byte through 128 MiB), `sha256`, `packageName` (`pl.jankonkol.animevault`), `version` (Android version name), `buildNumber` (Android version code) and `minAllowedBuild` (Android build floor). The Android and macOS build numbers are independent. Refresh legacy manifests that have an APK but omit the Android fields before enabling OTA. A manifest with no Android artifact reports that no Android release was published.

Android checks permission before download, then verifies the downloaded size, digest, package name, both version fields and the exact installed APK signer set. The file receives a unique installer URI. Updates signed by a rotated Android signing key need a separate rollout plan.
