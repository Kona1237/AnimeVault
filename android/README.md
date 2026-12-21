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

Catalog search uses AniList and then Jikan on empty results or errors. A local title alias can correct a query before transmission. Longer searches with no matches may retry one normalized keyword on AniList. Alien Stage (ALNST) uses MAL 55255. Up to 10 queries separated by newlines or semicolons (optionally commas) run individually. During outages or with “Tylko katalog offline” selected, exact titles take priority over aliases. If neither matches, fragments of three or more Unicode code points match titles before aliases. The offline sheet skips cover requests. AVC1 is an optional Rust-generated filter over TSV rows. CRC32 checks detect stale or damaged data and trigger direct TSV search. Regenerate after TSV changes from the android directory with `cargo run --locked --manifest-path ../rust/animevault_core/Cargo.toml --example catalog_index -- app/src/main/assets/catalog.tsv app/src/main/assets/catalog.avc`. The index is derived from [Anime Offline Database 2026-49](https://github.com/cedya77/anime-offline-database/tree/2026-49), distributed under [ODbL 1.0 and DbCL 1.0](https://github.com/cedya77/anime-offline-database/blob/2026-49/LICENSE). Regenerate it with `python3 build_catalog.py /path/to/aod.json.gz`. Displaying a missing or failed cover can also trigger a lookup by numeric MyAnimeList ID through these providers. The lookup excludes the title and failed URL. These requests use clients separate from Hub sync and carry no Hub credentials.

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

## Local discovery

Android uses the same Rust scoring library for host JVM tests and the app. Install Rust, Android NDK 28.2.13676358 (or set ANDROID_NDK_HOME), and the targets via `rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android`. Gradle invokes Cargo on macOS or Linux. Run `cargo fetch --locked --manifest-path ../rust/animevault_core/android/Cargo.toml` before an offline build. For a single ARM64 emulator use `-PanimeVaultAbi=arm64-v8a`. Weights apply per recommendation page. Tags are available when the knowledge pack supplies metadata.

## Opcjonalne wyszukiwanie lokalne Granite

W Ustawieniach wybierz razem [model_int8.onnx](https://huggingface.co/onnx-community/granite-embedding-97m-multilingual-r2-ONNX/resolve/536a9f241cb3f02a9c5995a1e708c784bd274859/onnx/model_int8.onnx) i [tokenizer.json](https://huggingface.co/onnx-community/granite-embedding-97m-multilingual-r2-ONNX/resolve/536a9f241cb3f02a9c5995a1e708c784bd274859/tokenizer.json). Import wymaga 123 159 770 B oraz 32 MiB zapasu. Aplikacja sama nie pobiera plików. Sprawdza oba SHA-256 przed instalacją oraz przed otwarciem sesji. Model jest w prywatnym katalogu wyłączonym z kopii zapasowych. Usuwanie dotyczy tylko kopii modelu w aplikacji i pamięci indeksu.

W Bibliotece wpisz pytanie i wybierz „Szukaj po znaczeniu”. Zwykłe wyniki pozostają na początku. Za nimi pojawia się do 10 dodatkowych wpisów spełniających filtry, z etykietą „Podobne znaczenie”. Można wrócić do wyszukiwania tekstowego. Bez modelu lub przy błędzie odczytu pozostaje wyszukiwanie tekstowe. Zakres to własna biblioteka, ponieważ TSV katalogu nie zawiera opisów.

ONNX Runtime 1.24.3, CPU, dwa wątki. Rust używa tokenizera 0.22.2, maksymalnie 96 tokenów z zachowaniem końcowego znacznika. Podobieństwo kosinusowe pierwszych wektorów CLS (384 wymiary). Indeks opisów jest szyfrowany lokalnie. Pierwsze otwarcie wymaga indeksowania, a kolejne sprawdzają zmienione opisy. Model i zapytania nie trafiają do telemetrii.

### Odtworzenie próby

W katalogu android umieść oba pliki w .verification/granite/fixture, zmieniając lokalną nazwę model_int8.onnx na model.onnx. Nie dodawaj ich do Git. Po rozwiązaniu zależności Gradle uruchom na izolowanym AnimeVault_API37:

```sh
ANDROID_SERIAL=emulator-5554 bash verification/granite.sh
```

Skrypt sprawdza sumy i używa osobnego pakietu lab. Tylko wariant lab z graniteFixture=true pakuje pliki testowe. Zbiór obejmuje 30 syntetycznych opisów po angielsku, 70 dodatkowych opisów i po jednej parafrazie PL/EN/JA na każdy z 30 opisów. Każde pytanie ma jeden oczekiwany rekord. Porównanie słów liczy wspólne słowa bez analizy morfologicznej, co ogranicza jego przydatność dla japońskiego. Pomiar obejmuje oba wyszukiwania biblioteki, model i sortowanie po rozgrzaniu, bez czasu pisania i renderowania. Wynik nie dowodzi jakości dla prywatnej biblioteki, automatycznego tagowania ani równoważności z oryginalnym modelem IBM.

## Okładki Coil 3

Coil 3.2.0 i Kotlin 2.1.21 na SDK 35. Nowy katalog covers-v3 ma limit 64 MiB i oddzielny format. Poprzedni katalog covers pozostaje nietknięty. Po zmianie wersji potrzebne jest ponowne zapełnienie, więc tryb offline początkowo może pokazać symbole zastępcze. Dwa katalogi mogą czasowo zajmować razem 128 MiB. Tylko jawnie skonfigurowany klient OkHttp obsługuje zatwierdzone adresy, odczyt offline trafia bezpośrednio do pliku.

Na AnimeVault_API37 z zainstalowanymi APK aplikacji i testów lab uruchom z android:

```sh
ANDROID_SERIAL=emulator-5554 bash verification/coil-migration.sh
```

Skrypt wypisuje katalog wyników. Przekaż katalog bazowy jako argument, aby sprawdzić limit +5%. Na obu wersjach użyj tego samego urządzenia, APK debug ARM64, 100 syntetycznych PNG 8×8 i identycznej siatki. Każdy z trzech procesów przewija w dół i w górę na rozgrzanie, potem powtarza oba przewinięcia po 4 s. Miarą jest mediana trzech p95 Android FrameMetrics.TOTAL_DURATION. Odrębny test otwiera ponownie cache, sprawdza źródło DISK, brak pobrania po chybieniu i brak wywołań transportu dla obcego hosta. Wynik względny emulatora nie jest celem płynności telefonu.

## Odzyskiwanie odtwarzania

Przy błędzie połączenia, DNS lub przerwanym odczycie odtwarzacz ponawia przygotowanie z pozycji błędu po 300 i 800 ms. To łączny budżet do ręcznego ponowienia albo zamknięcia odtwarzacza. Zatrzymanie ekranu anuluje oczekujące wywołania. Błędny manifest, odrzucony host, odpowiedź HTTP z błędem i błąd TLS nie otrzymują automatycznych ponowień. Ręczne „Spróbuj ponownie” rozpoczyna nową serię.

W katalogu android uruchom `bash verification/player-fixtures.sh`, zbuduj i zainstaluj APK debug i androidTest z `-PavLab=true`, następnie `ANDROID_SERIAL=emulator-5554 bash verification/player-recovery.sh` na AnimeVault_API37. Test używa rzeczywistego odtwarzacza i lokalnie generowanych strumieni. Awaria DNS jest wstrzykiwana przy otwarciu transportu lab, bez zmian globalnej sieci.

## Przenoszenie biblioteki

1. Na urządzeniu źródłowym wybierz w Ustawieniach „Eksportuj kopię”. Podaj i powtórz unikalne hasło (minimum 15 znaków innych niż białe, 6 różnych, maksymalnie 128). Zachowaj je oddzielnie. Nie ma odzyskiwania hasła.
2. Przed parowaniem na nowym urządzeniu wybierz „Wybierz kopię do przywrócenia”. Podaj hasło, sprawdź liczbę wpisów i ocen, potwierdź przywrócenie. Istniejący stan lub parowanie blokują import.
3. Sparuj nowy telefon. W Ustawieniach wybierz „Porównaj wersje”. Sprawdź konflikty, wybierz kopię lub Hub globalnie albo dla poszczególnych pozycji. Dopiero „Zatwierdź i wyślij” odblokowuje kolejkę. Domyślna wersja pochodzi z Huba. Jeśli ocenę ma tylko jedna strona, zostaje zachowana. Nowsza migawka wymaga ponownego wyboru.

Plik AVLIB02 składa się z nagłówka ASCII z LF, losowej soli 16 B, losowego nonce 12 B, szyfrogramu i tagu 16 B. AES-256-GCM uwierzytelnia także pierwsze 36 B. Klucz wyprowadza PBKDF2-HMAC-SHA256 z 600 000 iteracji. Aplikacja odrzuca zewnętrzne jawne kopie AVLIB01. Przed zmianą telefonu ponownie wyeksportuj bibliotekę z wersji obsługującej AVLIB02.

Wewnętrzny format AVLIB01 powstaje w pamięci. Rust sprawdza typy, limity (1–10 000 wpisów, 8 MiB JSON), unikalność ID, dozwolone pola i sumę przed podglądem. Kopia zawiera identyfikatory wpisu i MAL, tytuł, status, postęp, liczbę odcinków, ocenę, notatki, rok, czas modyfikacji i dane premiery. Nowa kopia z ustawień zawiera również widoczne tagi wraz z rangami, wagi gatunków i tagów oraz język tytułów. Nie kopiuje koperty synchronizacji, tożsamości urządzenia, kluczy, historii potwierdzeń, list rekomendacji ani mediów. Notatki są przenoszone bez redakcji. Zapis lokalny używa istniejącego mechanizmu synchronizacji pliku i atomowej zamiany.

Testy JVM z katalogu android uruchamia `./gradlew --offline :app:testDebugUnitTest :app:testReleaseUnitTest --tests '*PortableLibraryTest'`. Po zainstalowaniu aplikacji i testów wariantu lab na AnimeVault_API37 ustaw ANDROID_SERIAL tego emulatora i uruchom `bash verification/portable-sync.sh`. Próba obejmuje dwa izolowane repozytoria, zaszyfrowany transport AVS1 z syntetycznym Hubem, Android Keystore i ponowne otwarcie w drugim procesie. Nie obejmuje wyboru dokumentu systemowym selektorem ani rzeczywistego serwera.

## Zatwierdzanie tagów Granite

W szczegółach wpisu biblioteki z opisem i zainstalowanym modelem wybierz „Zaproponuj tagi z Granite”. Aplikacja porównuje wektor CLS opisu z pięcioma dwujęzycznymi opisami tematów (sport, muzyka, kosmos, gotowanie i zagadka). Rust szereguje do trzech tematów z zamkniętego zestawu. Wymaga podobieństwa cosinusowego ≥0,30 i przynajmniej jednej wskazówki słownej PL/EN. Każda z dwóch pierwszych różnych wskazówek dodaje 0,05 do rankingu. To próg podobieństwa, bez interpretacji jako prawdopodobieństwo. Można zaakceptować pojedynczy tag albo pominąć pozostałe bez zapisu. Poza tym zakresem propozycja może być nietrafna. Odrzucenie zamyka podgląd bez zmiany biblioteki. Zatwierdzenie dodaje lokalny tag do widoku, bez zastępowania ręcznych tagów i bez wysyłania zmiany do Huba. Potwierdzone tagi pozostają po restarcie i są włączone do zaszyfrowanej kopii z ustawień.

Przygotuj pliki jak w próbie Granite i uruchom `ANDROID_SERIAL=emulator-5554 bash verification/granite-tags.sh`. Test lab mierzy macro-F1 na pełnym zbiorze tags.tsv i sprawdza stan biblioteki przed zatwierdzeniem oraz po ponownym otwarciu.

## Trwały indeks semantyczny

Zatwierdzone bloki przeżywają zamknięcie procesu. Po nowym otwarciu lub zmianie migawki aplikacja sprawdza treść wpisów i przelicza tylko brakujące lub zmienione wektory. Przerwany fragment po ostatnim zapisie można przeliczyć. Przy jednej migawce kolejne pytania używają gotowego indeksu. Do rankingu dodatkowych pozycji trafiają wyłącznie rekordy zgodne z filtrami, poza listą dokładnych wyników. Odcisk wersji obejmuje wagi, tokenizer i sposób przetwarzania. Usunięcie modelu usuwa pliki indeksu.

Wektory znajdują się w katalogu aplikacji wyłączonym z backupu. Losowy klucz danych AES-256 jest zapisany wyłącznie po zabezpieczeniu AES-256-GCM kluczem z Android Keystore. W przypadku awarii dostępne pozostają wyniki tekstowe. Przy utracie klucza można usunąć model w ustawieniach i zaimportować go ponownie. Nie usuwa to biblioteki.

Po przygotowaniu danych Granite skrypt `verification/granite.sh` sprawdza jakość odpowiedzi i wznowienie w dwóch procesach lab. Test Rust ocenia osobno czas rankingu gotowych wektorów na hoście. Nie obejmuje modelu, marshallingu JNI ani renderowania.

Pomiar hosta uruchamia `bash android/verification/semantic-index.sh` z katalogu projektu. Zachowaj linię wyniku, rozmiar katalogu indeksu i parametry serii. Odbiór wymaga 100 zapytań i 30 000 rekordów, Recall@10 ≥0,99 oraz p95 najwyżej 80% p95 pełnego porównania.

## Indeksowanie w tle

Po wczytaniu modelu w Ustawieniach możesz rozpocząć pracę od razu lub włączyć dzienny harmonogram podczas ładowania. Android decyduje o dokładnym czasie. Pauza wstrzymuje też nowe uruchomienia z harmonogramu. Anulowanie zatrzymuje bieżącą pracę, zachowuje zapisane bloki i ustawienie harmonogramu. Usunięcie modelu usuwa indeks. Postęp jest aktualizowany po zatwierdzeniu porcji 128 pozycji i po końcowym zapisie. Przed zapisem nowej porcji wymagamy 32 MiB wolnego miejsca jako rezerwy. Wyszukiwanie tekstowe nie wymaga dostępu do modelu.

Odbiór obejmuje trzy niezależne próby. Rust `five_restarts_equal_clean_index` porównuje zawartość obu indeksów, JVM `IndexPassTest` sprawdza przerwania i liczbę wywołań kodera, a `ANDROID_SERIAL=… bash verification/index-worker.sh` w katalogu android uruchamia WorkManager i rzeczywisty model w izolowanym wariancie lab. Próby na 30 000 rekordów używają deterministycznych wektorów testowych.

## Test przenoszenia przez systemowy selektor

AVLIB02 nadal używa tego samego szyfrowania. W pamięci starsze kopie zawierają listę wpisów, a rozszerzone zawierają obiekt z listą i dodatkami. Nowa aplikacja odczyta oba warianty. Starszy klient nie odczyta rozszerzonego eksportu. Rust odrzuca m.in. nieznane pola, tagi bez odpowiadających wpisów i nieznane wagi. Ustawienia i tagi trafiają do tej samej atomowej operacji przywracania. Późniejsze wybory na telefonie mają pierwszeństwo. Tagi pozostają lokalne także po zmianie identyfikatora przy uzgodnieniu.

1. W katalogu android ustaw ANDROID_SERIAL własnego AnimeVault_API37. Uruchom `bash verification/migration-saf.sh prepare`. Powstaną dwie instalacje debug z różnymi identyfikatorami i prywatnymi katalogami prób. Samo przygotowanie nie zalicza testu.
2. Otwórz aktywność `pl.jankonkol.animevault.MigrationLabActivity` w pakiecie `pl.jankonkol.animevault.source.lab`. Przez „Eksportuj kopię” ustaw jednorazową frazę testową, w systemowym oknie zapisz nowy plik w Pobranych bez nadpisywania innych plików.
3. W tej samej aktywności `pl.jankonkol.animevault.target.lab` anuluj wybór i wykonaj `bash verification/migration-saf.sh empty`. Otwórz ponownie, wybierz plik, wpisz nieprawidłową frazę i powtórz kontrolę empty. Obie kontrole wymagają pustego profilu. Instrumentacja zamyka ekran.
4. Wybierz właściwy plik w instalacji docelowej, wpisz prawidłową frazę i zatwierdź 1000 wpisów z 1000 ocenami. Po komunikacie przywrócenia uruchom `bash verification/migration-saf.sh verify`. Sprawdza trzy rundy uzgodnienia z syntetycznym Hubem, ponowienie przerwanego transferu, 2000 tagów z rangami, jedną akceptację Granite, oceny, język i dwie wagi. Używaj tylko syntetycznych profili. Nie podłączaj osobistego konta.

## Kolejność dopasowań

Przy wpisanym zapytaniu w Bibliotece włącz „Najpierw tytuły i aliasy”. Pierwsze są całe znormalizowane tytuły i aliasy, potem trafienia prefiksowe słów z SQLite FTS4, następnie pozostałe fragmenty. Rust zachowuje kolejność bazową wewnątrz grup. Filtry, liczebności i podzbiór dopuszczony do wyszukiwania Granite nie zmieniają się. SQLite działa w pamięci na migawce biblioteki i powstaje dopiero przy korzystaniu z rankingu. Niedostępny indeks oznacza zwykłe wyniki tekstowe. Przełącznik pozwala wrócić do nich bez zmiany zapytania.

Po instalacji aplikacji i testów z -PavLab=true na AnimeVault_API37 ustaw ANDROID_SERIAL i uruchom z android `bash verification/hybrid-search.sh`. Pomiar obejmuje kompletne wyszukiwanie na rozgrzanej migawce, bez czasu budowania indeksu, debounce i renderowania.

### Okładki na później

W ustawieniach wybierz listę i próg zajętości wspólnej pamięci Coil (16, 32 albo 64 MiB).
WorkManager czeka na zweryfikowane Wi-Fi. Wznowienie sprawdza aktualny skład listy i pomija trafienia dyskowe.
Limit dotyczy pobierania w tle. Zwykłe przeglądanie może nadal wykorzystać do 64 MiB.
Cache podlega eksmisji LRU i czyszczeniu przez Androida. Nie stanowi kopii biblioteki.
Na izolowanym AVD po instalacji wariantu lab i testowego APK uruchom
`bash verification/cover-prefetch.sh`. Test używa przechwyconych odpowiedzi PNG i dwóch procesów.

### Audio i napisy w Media3

W karcie odtwarzacza podaj MP4 albo HLS. Opcjonalnie dołącz pliki WebVTT PL i EN przez HTTPS
z tego samego hosta. W odtwarzaczu wybierz preferowany język audio i napisów, tryb automatyczny
lub wyłącz napisy. Menu języków korzysta z oznaczeń dostępnych ścieżek Media3.
Preferencje przechowują jedynie kody języków i tryb. Pozycja i pauza korzystają ze stanu
odtwarzanej aktywności, bez dodatkowego dziennika odwiedzonych URL.
Po zamknięciu zadania ręcznie nowe otwarcie zaczyna się od początku.

Przed zbudowaniem lab uruchom `bash verification/player-fixtures.sh` oraz
`bash verification/track-fixtures.sh` (FFmpeg). Po instalacji obu APK lab na izolowanym
AnimeVault_API37 wykonaj `bash verification/player-tracks.sh` i `bash verification/player-recovery.sh`.
Pierwszy test przełącza języki, kontroluje wybrane ścieżki, treść aktywnego WebVTT,
pauzę i pozycję po 20 obrotach oraz blokowanie obcych hostów. Używa syntetycznych tonów.

### Łączenie FTS z Granite

W bibliotece po instalacji opcjonalnego modelu wybierz „Połącz tekst i znaczenie”.
Dokładne trafienie wyłącza poszerzanie wyników dla danego zapytania. W przeciwnym
razie do wyników FTS dołącza do dziesięciu dodatkowych wpisów z przefiltrowanej biblioteki.
Etykiety wyjaśniają źródło dopasowania. Brak lub błąd modelu zachowuje listę tekstową.
Na izolowanym AVD z plikami testowymi Granite wykonaj `bash verification/semantic-fusion.sh`.
Test używa jedynie modelu testowego pakietu lab, w tym kontrolowanej próby uszkodzenia.

### Wznawianie pracy po przerwaniu

Po zainstalowaniu wariantu lab i jego testów wykonaj `bash verification/cover-worker.sh`.
Pierwsza instrumentacja przerywa pracę w trakcie, druga sprawdza odzyskanie tego samego
zadania po zmianie PID. Zmiana listy jest uwzględniana przy kolejnym przebiegu.
Licznik ostatniego zapisu w ustawieniach jest wskazówką. Źródłem prawdy przy wznowieniu
jest zawartość dysku Coil. WorkData nie zawiera adresów, nazw ani danych biblioteki.

### Dostępność odtwarzacza

Przycisk audio przełącza kolejne obsługiwane ścieżki, także w obrębie języka.
Przytrzymanie przywraca automatyczny wybór audio. Numer identyfikuje wariant,
a nazwa audiodeskrypcji pojawia się tylko dla oznaczonej roli Media3.
Preferencje przechowują ostatni indeks, rolę i skrót SHA-256 adresu do rozpoznania
źródła, bez zapisu adresu w preferencjach lub telemetrii. Napisy mają rozmiary
100%, 150% i 200% oraz tryb biały na czarnym. Tab i Shift+Tab przemieszczają
fokus w obrębie paska, Enter uruchamia przycisk.
Przed budową lab uruchom również `bash verification/accessibility-fixtures.sh`,
następnie po instalacji `bash verification/player-accessibility.sh`.
Zewnętrzne WebVTT mają limit 4 MiB na plik również przy nieznanym rozmiarze odpowiedzi.
Media3 1.9.4 przetwarza WebVTT w trakcie ekstrakcji. SidecarParsers dodaje wyłącznie w zewnętrznych
napisach pustą próbkę wyznaczającą koniec ostatniej kwestii. Po wygenerowaniu danych przez
`bash verification/accessibility-fixtures.sh` oraz instalacji lab wykonaj `bash verification/caption-seek.sh`.
Test porównuje pozycję i tekst po 100 przewinięciach na pauzie, także dla ostatniego napisu.

### Wyszukiwanie wielojęzyczne

Wersja v3 indeksuje dostępne opisy. Gdy ich brak, używa tytułu, aliasów i tagów.
Model i rodzaj agregacji wchodzą w skład identyfikatora indeksu.
Po aktualizacji uruchom indeksowanie w ustawieniach Granite lub pozwól, aby zrobiło to
pierwsze wyszukiwanie po znaczeniu. Dane biblioteki pozostają bez zmian.
Wyszukiwanie tytułów toleruje szerokość znaków i polskie litery bez akcentów,
zachowując rozróżnienie dźwięczności w japońskich sylabariuszach.

Opcjonalny [multilingual-e5-small](https://huggingface.co/Xenova/multilingual-e5-small/tree/761b726dd34fb83930e26aab4e9ac3899aa1fa78) korzysta ze średniej wektorów tokenów i osobnych prefiksów query i passage. Import dwóch plików lokalnych sprawdza przypisane sumy SHA-256. Zmiana modelu wymaga usunięcia poprzedniego w ustawieniach i ponownego zbudowania indeksu. Modele pozostają poza APK Release.

Do testu umieść z tej rewizji pliki `onnx/model_quantized.onnx` i `tokenizer.json` bez podkatalogów w `.verification/granite/e5/`. Na izolowanym AVD z ustawionym ANDROID_SERIAL wykonaj `bash verification/multilingual-search.sh`.
Pierwszy przebieg oblicza 30 tys. wektorów. Kolejne korzystają z lokalnego indeksu.
Każdy z trzech języków ma odrębne 100 par. Pozostałe 29 700 opisów to unikalne
kombinacje zawodów, przedmiotów i miejsc ze wspólnego szablonu. Test mierzy
wyszukanie parafrazy w tym samym języku, bez tłumaczenia między językami.

### Przygotowanie do podróży

W ustawieniach okładek wybierz listę i 16, 32 albo 64 MiB. „Przygotuj do podróży” zleca pobranie dostępnych okładek przez Wi-Fi i uruchamia lokalne indeksowanie całej biblioteki, jeśli jest model. Przy wstrzymanym zadaniu okładek najpierw je wznów lub anuluj. Po zakończeniu wybierz „Sprawdź stan na urządzeniu”. Licznik obejmuje unikalne, dozwolone adresy. Odczyt stanu sprawdza aktualne wpisy na dysku, możliwość zbudowania FTS w pamięci i zgodność wektorów z opisami. Powtórz sprawdzenie po zmianie biblioteki lub usunięciu danych z cache. Android może zwolnić pamięć podręczną. Tryb „Tylko zapisane okładki” nie wyłącza synchronizacji. Oczekujące zmiany sparowanego urządzenia trafiają do kolejki z warunkiem połączenia sieciowego.

Odbiór wyłącznie w izolowanym AnimeVault_API37 z ustawionym ANDROID_SERIAL, z katalogu android. Wykonaj `bash verification/offline-trip.sh prepare`, zrestartuj system Android tego AVD bez usuwania danych i wykonaj `bash verification/offline-trip.sh resume`. Quick Boot bez zmiany BOOT_COUNT jest odrzucany. Wariant lab używa własnej bazy i syntetycznych transportów, a test przygotowawczy zeruje tylko testowy cache obrazów. Z zainstalowanym modelem test sprawdza też zgodność 500 wpisów indeksu po restarcie.

### Wyszukiwanie między językami

W ustawieniach wybierz lokalny model paraphrase-multilingual-MiniLM-L12-v2 i jego tokenizer, a w bibliotece „Połącz tekst i znaczenie”. Np. polskie pytanie o ratowanie wieloryba może odnaleźć angielski opis. Nie jest potrzebne pobranie tłumaczenia. Propozycje tagów nadal wymagają osobnej akceptacji. W E5 opis pełni rolę zapytania, a definicja tagu rolę dokumentu. Słownik podpowiedzi tagów ma wskazówki PL/EN, bez gwarancji dla japońskiego.

Na osobnym AnimeVault_API37 ustaw ANDROID_SERIAL i przygotuj Granite i E5 jak wyżej. Do katalogu `.verification/granite/mini/` skopiuj pliki `onnx/model_quantized.onnx` i `tokenizer.json` bez podkatalogów z [przypiętej rewizji MiniLM](https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2/tree/2c4055b12046f11709e9df2c122e59ffbdc2f900). Uruchom `bash verification/cross-language.sh`. Wariant lab wymienia własny model i jego odtwarzalny indeks. Test mierzy Granite i E5 jako punkty odniesienia oraz MiniLM jako kandydata na tych samych tłumaczeniach syntetycznych. Kolejność oznacza język zapytania → język opisu. Liczymy trafienia konkretnego bohatera i sceny w pierwszej dziesiątce, czas od zapytania do listy wyników po rozgrzaniu oraz średnią F1 pięciu tagów. Sprawdzenie biblioteki porównuje bajty przed i po propozycjach.

### Powrót do pobierania po przerwie

W „Podróż offline” wybierz listę i sprawdź stan. Lista braków pokazuje jeden tytuł dla każdego unikalnego dozwolonego adresu. Wpisy bez dostępnego adresu są liczone osobno. Po zwiększeniu budżetu lub zwolnieniu miejsca ponów brakujące okładki. Aplikacja sprawdza dysk ponownie przed pobraniem, zostawia 8 MiB na zmiany biblioteki i zakłada 128 KiB zapasu na miniaturę. To próg rozpoczęcia pobrania. Po przekroczeniu budżetu usuwa właśnie pobrany wpis. DNS i połączenia kolejki są przypisane do aktywnego, zweryfikowanego Wi-Fi bez transportu komórkowego.

Na izolowanym AnimeVault_API37 z APK lab i testowym APK uruchom kolejno `bash verification/trip-recovery.sh prepare`, `bash verification/trip-recovery.sh resume` i `bash verification/trip-recovery.sh finish`. Między fazami wykonaj po jednym pełnym restarcie Androida, bez czyszczenia danych. Używamy syntetycznych przerw transportu i symulacji braku miejsca, rzeczywistego dysku Coil oraz repozytorium i licznika rozruchów Androida.

### Powrót do odtwarzania i uzgadnianie po podróży

Dla przewijalnych materiałów MP4 i HLS odtwarzacz przechowuje lokalnie pozycję, dźwięk i napisy dla maksymalnie 64 źródeł. Kluczem jest skrót SHA-256 pełnego adresu. Zmiana parametrów adresu może rozpocząć nową sesję. Koniec materiału zeruje pozycję, transmisje na żywo są pomijane. Zakładki pozostają na tym urządzeniu. Między instalacjami uzgadniane są postępy odcinków i oceny biblioteki.

Po przygotowaniu plików odtwarzacza jak wyżej zainstaluj na izolowanym AnimeVault_API37 oba zestawy APK debug i androidTest. Pierwszy zbuduj z `-PavLab=true`, drugi z `-PavLab=true -PavPeer=true`. Dla wybranego ANDROID_SERIAL uruchom w katalogu android `bash verification/playback-handoff.sh` oraz `bash verification/trip-conflicts.sh`. Pierwszy test sprawdza zamknięcie aktywności i kolejny proces. Drugi wymaga dwóch różnych UID i przekazuje między nimi tylko testowe koperty AVS1. Nie wymaga podłączania telefonu ani produkcyjnego Huba.

### Wyszukiwanie w długich opisach

Wersja v4 zastępuje v3 przy następnym indeksowaniu. Każdy dostępny opis ma oddzielne fragmenty. Dłuższe akapity są dzielone w pobliżu granic zdań i słów z rezerwą na tokeny specjalne. Do rankingu trafia najwyższa zgodność spośród fragmentów wpisu po ograniczeniu do dozwolonych identyfikatorów. Model i tokenizer pozostają lokalne. Indeks przechowuje zaszyfrowane wektory i skróty tekstu w katalogu modelu, bez modyfikacji pliku biblioteki. Więcej fragmentów wymaga więcej miejsca.

Na AnimeVault_API37 z ustawionym ANDROID_SERIAL i plikami MiniLM jak wyżej wykonaj `bash verification/long-synopsis.sh`. Zestaw 300 par jest syntetyczny, z odpowiedzią po długim wstępie i osobnym drugim opisem. Pomiary nie obejmują renderowania listy.

### Listy do zachowania w podróży

W ustawieniach okładek wybierz chronione listy i limit. Podgląd uwzględnia brakujące pliki oraz rozmiar lokalnych miniatur. Gdy chronione pliki przekraczają budżet, aplikacja blokuje zmianę. Podgląd traci ważność po zmianie cache. Ochrona dotyczy polityki aplikacji. Android nadal może opróżnić katalog cache.

Na izolowanym AnimeVault_API37 po instalacji wariantu avLab i APK testów uruchom z katalogu android kolejno `bash verification/trip-priorities.sh prepare`, `bash verification/trip-priorities.sh resume` oraz `bash verification/trip-priorities.sh finish`. Między fazami zrestartuj AVD dokładnie raz bez czyszczenia danych. Ustaw ANDROID_SERIAL na numer tego emulatora.

### Pozycja na innym urządzeniu

Domyślnie transfer jest wyłączony. W odtwarzaczu włącz zgodę, utwórz i skopiuj ID materiału. Zachowaj je do kolejnych odtworzeń. Po odtworzeniu wybierz eksport i ustaw silne hasło. Przekaż plik .avpos oraz ID odbiorcy, hasło osobnym kanałem. Na drugim urządzeniu włącz zgodę, wklej to samo ID, zaimportuj plik i podaj aktualny adres źródła. Nie używaj jednego ID dla różnych materiałów.

Zgoda dotyczy bieżącej sesji. Jej wyłączenie nie usuwa już zapisanych danych. Plik AVPOS02 chroni AES-256-GCM z kluczem wyprowadzanym przez PBKDF2-HMAC-SHA256 (600 tys. iteracji). Zawartość to wersjonowany rekord z UUID v4 materiału, licznikiem zmian i pozycją w ms. Wyższy licznik wygrywa, przy równym liczniku wybierana jest dalsza pozycja. Import nie zwiększa licznika. Android Keystore chroni osobny klucz AES-256-GCM dla punktów lokalnych, UUID służy jako indeks oraz dane uwierzytelniane.

Odbiór na AnimeVault_API37 z dwiema instalacjami lab i ich testami (avLab i avLab z avPeer) przez `bash verification/cross-device-resume.sh` z ustawionym ANDROID_SERIAL. Skrypt przekazuje zaszyfrowane rekordy między UID, bez klikania systemowego selektora dokumentów.

### Odbudowa długich opisów

Na dedykowanym AnimeVault_API37 ustaw ANDROID_SERIAL i uruchom z android `bash verification/index-recovery.sh`. Wymagane są pliki MiniLM z istniejącego testu long-synopsis, skrypt sprawdza ich sumy. Próba odtwarza indeks wyłącznie w pakiecie lab. Po przygotowaniu 30 tys. wpisów zmienia 1000 zakończeń. Pięć kontrolowanych zakończeń procesu w fazach 1–5 jest wymaganych dopiero po potwierdzeniu trwałej partii i sprawdzeniu aliasów. Skrypt wymaga nowych PID i pomyślnego końcowego otwarcia.

Wektory zachowują klucz przechowywania również po przesunięciu fragmentu. Rust dopasowuje skróty tekstu w obrębie jednego wpisu. Najpierw publikowany jest spójny podzbiór aktualnych fragmentów, następnie brakujące wektory w partiach po 128 wpisów. Przerwanej, niezatwierdzonej partii nie można ponownie użyć z pamięci. Wyniki dokładne omijają blokadę modelu.

### Naprawa pakietu podróżnego

W ustawieniach podróży sprawdź stan na urządzeniu. Liczniki rozróżniają brak pliku i błąd dekodowania. Naprawa pobiera najpierw chronione pozycje, z zachowaniem budżetu i wymogu Wi-Fi. Na API 28+ ImageDecoder odrzuca obrazy zdekodowane częściowo. Na API 26–27 BitmapFactory może zaakceptować niektóre ucięte pliki.

Odbiór na izolowanym AnimeVault_API37 wymaga pakietu avLab, APK testów i ANDROID_SERIAL. Uruchom w android `bash verification/trip-repair.sh prepare`, po jednym restarcie AVD `bash verification/trip-repair.sh resume`, a po kolejnym `bash verification/trip-repair.sh finish`. Nie czyść danych. Próba modyfikuje tylko osobny katalog syntetycznych plików. Pięć okien Wi-Fi i pięć powrotów sieci komórkowej są sterowane w transporcie testowym.

### Podgląd, odrzucenie i usunięcie pozycji

Po wyborze pliku i podaniu hasła sprawdź pozycję lokalną, przychodzącą i wynik uzgodnienia. Zatwierdzenie wymaga niezmienionego zapisu lokalnego. Odrzucenie zamyka podgląd, cofnięcie zgody dodatkowo unieważnia sesję. Usunięcie wymaga potwierdzenia dla konkretnego ID. Nie usuwa dokumentu zewnętrznego.

Próba SAF wymaga dwóch pakietów lab jak w teście cross-device-resume. Ustaw ANDROID_SERIAL dla AnimeVault_API37 i uruchom w android `bash verification/resume-documents.sh`. Używaj wyłącznie izolowanego AVD i nowego pustego folderu. Każdy wybór ma limit 180 s.

1. Na CREATE zapisz 3501.avpos–3520.avpos po kolei w tym folderze.
2. Przy cancel=1 wróć bez wyboru w pięciu oknach zapisu i pięciu otwarcia.
3. Dwa razy wybierz na OPEN pliki w kolejności malejącej 3520–3501. Kieruj się komunikatem wait. Pierwsza seria sprawdza cofnięcia zgody i odmowy, druga akceptację.
4. Poczekaj na wznowienia i PASS cleanup=OK. Instrumentacja usuwa własne syntetyczne rekordy z obu instalacji. Pliki w wybranym folderze zostają. Nie używaj ich w kolejnej próbie.

Selektor obsługuje operator, a decyzje podglądu sprawdza instrumentacja na produkcyjnym mechanizmie zgody. Nie jest to pomiar użyteczności dialogów Compose.

### Pomiar indeksu kandydatów

W katalogu android uruchom `bash verification/search-candidates.sh` na izolowanym AnimeVault_API37 z ANDROID_SERIAL i plikami MiniLM jak dla index-recovery. Oba warianty rankingu dostają ten sam wektor i tę samą listę dozwolonych ID. Pary zmieniają kolejność po każdym zapytaniu. Rust porównuje znormalizowane wektory przed współdzieleniem wyniku punktowania. Indeks jest odtwarzalny w RAM, bez zmian formatu zaszyfrowanych danych.

Plik receipt.json w wypisanym katalogu zawiera Recall@10, p95 punktowania Rust i p95 obejmujące JNI. Kod 0 kwalifikuje kandydata, 3 oznacza ważny pomiar i pozostawienie dokładnego rankingu. Pozostałe błędy wymagają diagnozy. Kod nie przełącza wariantów produkcyjnych automatycznie.

### Integralność miniatur

Na obu izolowanych AVD AnimeVault_API26 i AnimeVault_API37 z zainstalowaną parą APK lab i wybranym ANDROID_SERIAL uruchom osobno `bash verification/trip-integrity.sh`. Wymagane są dwa kompletne wyniki. Test korzysta z kontrolowanego transportu i symuluje spadek dostępnego miejsca w trakcie naprawy.

Metadane Coil 3.2 przechowują sumę SHA-256 wiążącą klucz i bajty miniatury. Nie zawierają adresu. Niezgodność istniejącej sumy wymaga ponownego pobrania. Jeżeli nie ma ani wcześniejszej sumy Coil, ani niezależnego wpisu, dekodowalna miniatura pozostaje oznaczona jako „Bez znanej sumy”. Przy aktualizacji Coil ponownie sprawdź format rekordu i układ plików dyskowych.

### Transfer ustawień Media3

W karcie odtwarzacza wpisz to samo trwałe ID na obu instalacjach. Zgoda na transfer jest domyślnie wyłączona. Osobno zaznacz język audio, język lub wyłączenie napisów i audiodeskrypcję. Wybór obowiązuje dla danego ID i bieżącej zgody. Ustawienia zaznacz przed odtwarzaniem oraz przy eksporcie i imporcie. Import wymaga zatwierdzenia podglądu. Przy braku ścieżki odtwarzanie czeka na decyzję o zamienniku.

Sama pozycja zachowuje format AVPOS02 (112 B). Rekord z opcjami ma format AVPOS03 (137 B). Oba używają AES-256-GCM. Ustawienia nie zawierają źródła ani nazw ścieżek. Brak zaznaczeń pozwala wyeksportować pozycję dla starszego odbiorcy.

Na AnimeVault_API37 po instalacji par aplikacja/test lab i lab.peer z próbkami tracks oraz roles uruchom `bash verification/resume-accessibility.sh` w katalogu android z ustawionym ANDROID_SERIAL. Skrypt wymaga odrębnych UID. Przenosi syntetyczne zaszyfrowane rekordy między instalacjami, sprawdza aktywne ścieżki i widoczne teksty napisów w Media3 oraz kontroluje pliki JSONL. Systemowy selektor dokumentów ma osobny test ResumeDocumentsTest.

### Wpisywanie w wyszukiwarce

Na izolowanym AnimeVault_API37 ustaw ANDROID_SERIAL i uruchom w android `bash verification/search-typing.sh`. Test używa zegara ramek Compose. Po rozgrzaniu mierzy od zmiany tekstu do opublikowania wyniku, łącznie z opóźnieniem 120 ms i ewentualnym unieważnieniem przez zmianę filtra lub biblioteki. Nie mierzy pracy klawiatury ani rysowania listy przez GPU. Porównuje uporządkowane dziesiątki z wyszukiwaniem synchronicznym. Wypisany katalog zawiera 300 czasów w timings.jsonl i skróty badanych plików. Tryb FTS sprawdza osobno `bash verification/hybrid-search.sh`.

### Odzyskiwanie sum po utracie metadanych

W przygotowaniu do podróży wybierz „Sprawdź stan na urządzeniu”. Liczba zapisanych miniaturek obejmuje także obrazy bez potwierdzonej zgodności. Można je wyświetlić i rozwinąć ich listę. Niezależny wykaz w noBackupFilesDir/cover-manifest-v1 używa skrótów kluczy i rekordów po 64 B bez adresów. Wchodzi do logicznego budżetu cache. Suma wykrywa przypadkowe uszkodzenie, nie poświadcza pochodzenia obrazu.

Na obu izolowanych AVD z lab uruchom w katalogu android `bash verification/trip-manifest.sh` oraz `bash verification/trip-integrity.sh`. Pierwszy test wymaga trzech różnych PID i zachowania katalogu między fazami. Sprawdza przeniesienie cache, utratę metadanych, częściową naprawę i rozpoznanie braku obu sum.

### Zbiorczy transfer pozycji odtwarzania

W karcie odtwarzacza wybierz eksport wielu pozycji. Wskaż od 1 do 100 identyfikatorów, opcjonalnie audio, napisy i audiodeskrypcję osobno dla każdego. Zapisz dokument przez systemowy selektor i przekaż hasło innym kanałem. Na odbiorcy wybierz import, otwórz plik, rozstrzygnij każdą pozycję i potwierdź. Po zmianie lokalnych danych od czasu podglądu wymagany jest nowy przegląd.

AVBAT01 korzysta z AES-256-GCM i uwierzytelnia nagłówek. Test na API 37 z lab i lab.peer oraz ich APK testowymi uruchom w katalogu android przez `BATCH_SAF=1 bash verification/resume-batch.sh`. Zapisz nowy plik o wygenerowanej nazwie, anuluj pierwszy wybór po stronie odbiorcy, następnie otwórz zapisany plik. Domyślny tryb bez BATCH_SAF sprawdza sam transfer szyfrogramu bez selektora.

### Kontrola telemetrii z instalacji testowej

Po zakończeniu instrumentacji na AnimeVault_API26 albo AnimeVault_API37 ustaw ANDROID_SERIAL i uruchom w katalogu android `bash verification/lab-events.sh SEARCH` (lub SEMANTIC albo COVER_CACHE). Skrypt sprawdza uprawnienia katalogu i wszystkich zachowanych generacji w osobnym katalogu ostatniej udanej próby danego typu w cache pakietu lab. Wiersze trafiają wyłącznie do walidatora Rust przez standardowe wejście. Wynik zawiera tylko liczby. Nie określa liczby wpisów usuniętych przez rotację i nie obejmuje prywatnego katalogu wydania produkcyjnego.

### Wyszukiwanie przy otwarciu biblioteki

Przy zimnym indeksie aplikacja może pokazać do 24 wstępnych trafień z aktywnymi filtrami w kolejności biblioteki. Skan kończy się po 100 ms lub zebraniu kompletu. Jeżeli w tym czasie nie znajdzie trafienia, interfejs czeka na pełny wynik. Podgląd nie określa końcowej liczby ani kolejności. FTS pracuje w tle na bieżącej generacji. Przy włączonej semantyce dopiero wynik końcowy jest uzupełniany przez model.

Na API 37 z aktualną parą lab uruchom w android `bash verification/search-cold-hybrid.sh`. Zestaw 30 świeżych indeksów mierzy publikację podglądu pierwszej litery dla zapytań z trafieniami. Plik timings.jsonl rozdziela czas pierwszej odpowiedzi i czasy końcowego rankingu dla dziesięciu zapytań na indeks. Osobno uruchom `bash verification/search-typing.sh`, `bash verification/hybrid-search.sh` oraz po przygotowaniu modelu `bash verification/semantic-fusion.sh`. Nie uruchamiaj kompilacji podczas pomiaru.

### Ponowne potwierdzanie miniatur

W ustawieniach okładek wybierz listy i sprawdź liczbę oraz szacowany rozmiar na podstawie lokalnych plików. Rzeczywista odpowiedź może być większa. Aplikacja pobiera przez Wi-Fi tylko pliki bez potwierdzenia, sprawdza miejsce i ogranicza pojedynczą odpowiedź do 4 MiB. Po przerwaniu ponów akcję. Potwierdzone pozycje są pomijane.

Na każdej z instalacji lab API 26 i 37 uruchom kolejno `bash verification/trip-revalidate.sh`, `bash verification/lab-events.sh COVER_CACHE`, `bash verification/trip-manifest.sh` oraz `bash verification/trip-integrity.sh`. Test korzysta z dysku Coil oraz kontrolowanego transportu i stanów sieci.

### Przegląd importu po obrocie

Po odszyfrowaniu dokumentu zatwierdź lub odrzuć każdą pozycję. Obrót zachowuje otwarty przegląd i wybory w pamięci procesu. Zakończenie przeglądu usuwa je. Po utracie procesu otwórz dokument ponownie, wyraź zgodę i podaj hasło. Ekran hasła nie odtwarza tekstu po obrocie.

Na API 37 z zainstalowaną parą APK lab uruchom `bash verification/resume-review-lifecycle.sh`. Każdy etap instrumentacji ma inny PID. Test korzysta z kontrolowanego wyboru dokumentu, prawdziwego FileProvider, Android Keystore i widoków Compose. Oddzielny test selektora systemowego opisano w etapie 41.
