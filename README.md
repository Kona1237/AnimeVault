# Anime Vault

Natywna aplikacja macOS do lokalnego zarządzania listą anime. Dane są przechowywane w SQLite przez SwiftData; projekt nie potrzebuje żadnych zewnętrznych pakietów.

Baza jest wyłącznie lokalna (CloudKit jest wyłączony) i znajduje się w `~/Library/Application Support/AnimeVault/AnimeVault.sqlite`. Jeśli poprzednia baza deweloperska okaże się niezgodna lub uszkodzona, aplikacja najpierw przeniesie ją — razem z plikami WAL — do `~/Library/Application Support/AnimeVault/Backups/`, a dopiero potem utworzy pustą bazę.

## Wymagania

- macOS 14 Sonoma lub nowszy
- Xcode 15 lub nowszy

## Uruchomienie

1. Otwórz `AnimeVault.xcodeproj` w Xcode.
2. Wybierz schemat **AnimeVault** oraz **My Mac**.
3. Naciśnij `⌘R`.

Alternatywnie, z katalogu projektu:

```sh
xcodebuild -project AnimeVault.xcodeproj -scheme AnimeVault -configuration Debug build
```

Przed podpisaniem aplikacji zmień przykładowy identyfikator `com.example.AnimeVault` na własny, unikalny Bundle ID. Szczegółowa instrukcja publicznego repozytorium i wydania znajduje się w pliku `PUBLIKACJA.md`.

## Najważniejsze zachowania

- **Importuj MAL** przyjmuje natywny XML MAL. Niepoprawny root albo brak wpisów `<anime>` zatrzymuje import; nieprawidłowe `series_animedb_id` pomija tylko dany wpis i zapisuje czerwony raport z linią oraz tytułem. Po zapisie aplikacja automatycznie pobiera partiami metadane dla wpisów bez danych (cover, banner, opis, gatunki, tematy, studia i odcinki), używając MAL ID przez AniList z fallbackiem Jikan.
- **Dodaj anime** przeszukuje kolejno AniList, Jikan i Kitsu. Metadane (tytuły, obraz, opis, typ, odcinki, gatunki/tematy, sezon, rok i studio, gdy źródło je zwraca) są zapisywane lokalnie. Brak MAL ID jest wyraźnie oznaczony.
- **Eksportuj do MAL** tworzy UTF-8 XML zgodny z importem MAL; eksport może obejmować tylko lokalnie zmienione wpisy albo całą bazę. Każdy eksportowany wpis otrzymuje `update_on_import=1`.
- W widoku szczegółów ocena ma picker i pole ręczne. Wartości są synchronizowane, a wpis poza zakresem 1–10 jest odrzucany.
- W szczegółach anime menu **Kopiuj tytuł** kopiuje wariant wyświetlany, angielski albo romaji; w pasku narzędzi biblioteki można skopiować wszystkie tytuły z aktualnego filtra.
- Biblioteka ma filtry statusu, gatunku i dokładnej oceny (w tym „bez oceny”), a sortowanie obejmuje ocenę rosnąco i malejąco. Przełącznik **Tytuły** wybiera globalnie nazwę angielską albo romaji — także dla kopiowania i sortowania.
- Domyślny widok jest zwijaną listą: po lewej cover, a obok tytuł, ocena i gatunki w jednym wierszu. Przycisk rozwinięcia pokazuje opis, studio, datę premiery i pozostałe dane. Tryb **Szybka ocena** ogranicza każdy wiersz do grafiki, nazwy, bieżącej oceny oraz zsynchronizowanych kontrolek oceny.
- Tryb **Kalendarz** pobiera z AniList dokładny czas i numer następnego odcinka anime oznaczonych jako `Watching`, grupuje emisje według dnia i pozwala szybko oznaczyć wszystkie już dostępne odcinki jako obejrzane. Zmiana postępu ustawia lokalny znacznik eksportu MAL.
- Kalendarz pobiera duże biblioteki w małych paczkach i zachowuje częściowe wyniki, jeśli AniList odrzuci pojedyncze zapytanie. Komunikat błędu zawiera teraz kod HTTP lub szczegół błędu GraphQL/dekodowania.
- Okno **Dodaj anime** umożliwia zaznaczenie wielu wyników checkboxami i zapisanie ich jednym przyciskiem; po pojedynczym dodaniu okno pozostaje otwarte.
- Dokładny opis anime jest natywnym prawym inspectorem. Przycisk **Ukryj opis / Pokaż opis** w toolbarze zwalnia miejsce m.in. dla kalendarza i katalogu sezonowego.
- Tryb **Sezonowe anime** udostępnia rozwijane sezony z trzech kolejnych lat. Dane pochodzą z AniList i obejmują plakat, tytuły, oficjalną datę premiery, typ, odcinki, gatunki i opis. Nowe anime można dodać bezpośrednio jako `Dropped` albo z innym statusem.
- Daty katalogowe są zapisywane jako `YYYY-MM-DD`, a w interfejsie wyświetlane w stabilnym formacie angielskim, np. `Apr 12, 2026` (nie `2.026`).

Podczas ostatniej weryfikacji projekt skompilowano pomyślnie poleceniem `xcodebuild` w konfiguracji Debug dla architektur Apple Silicon i Intel.

## Bezpieczna synchronizacja dwukierunkowa MAL

Przycisk **Synchronizuj MAL** otwiera kontrolowany, czteroetapowy proces. AnimeVault jest bazą nadrzędną:

1. Zapisz `MAL Client ID` i dokładny redirect URI `animevault://oauth/mal`, następnie połącz konto przez OAuth2/PKCE. Token, refresh token i ewentualny client secret są przechowywane w macOS Keychain, a nie w zwykłych ustawieniach ani bazie SQLite.
2. Kliknij **Sprawdź zmiany i utwórz backup**. Aplikacja tylko odczytuje MAL, a następnie zapisuje lokalny snapshot JSON, eksport XML i snapshot zdalnego stanu. Na tym etapie nic nie zmienia na MAL.
3. Sprawdź plan. Lokalne zmiany do wysłania są zaznaczone, natomiast anime istniejące wyłącznie na MAL domyślnie nie są zaznaczone. Różnice dotyczące już istniejących lokalnych wpisów są tylko pokazane i ignorowane.
4. Kliknij **Wykonaj zaznaczone operacje**. Do MAL trafiają wyłącznie status, ocena i liczba obejrzanych odcinków. Z MAL można dodać brakujący wpis wyłącznie po ręcznym zaznaczeniu; kopiowany jest wtedy tylko status, a lokalna ocena i postęp wynoszą 0.

Każda operacja ma osobny log powodzenia lub błędu. Żądania są wykonywane kolejno, z ponowieniem dla `429` i `5xx`; `401` uruchamia pojedyncze odświeżenie tokenu. Codziennie przy uruchomieniu aplikacji powstaje logiczny backup biblioteki. Przed synchronizacją i przed przywróceniem kopii tworzony jest dodatkowy snapshot.

Backupy aplikacji znajdują się w `~/Library/Application Support/AnimeVault/Backups/LibrarySnapshots/`. Można je przywrócić w panelu synchronizacji; przed zastąpieniem bieżącej biblioteki aplikacja automatycznie tworzy kopię `BeforeRestore`.

### Rejestracja aplikacji MAL

1. Otwórz panel klientów API MAL: <https://myanimelist.net/apiconfig> i utwórz klienta do prywatnego użytku.
2. Ustaw redirect URI dokładnie na `animevault://oauth/mal`. Schemat `animevault` jest już zarejestrowany w `Info.plist` projektu.
3. Skopiuj Client ID do panelu synchronizacji. Client secret pozostaw pusty, jeżeli MAL pozwala klientowi publicznemu wymieniać kod z PKCE. Sekret wpisany w aplikacji jest bezpieczniejszy w Keychain niż w kodzie, ale aplikacja desktopowa nie potrafi zagwarantować, że sekret nigdy nie zostanie wydobyty. Jeżeli MAL wymusi sekret i ochrona ma być silniejsza, wymianę tokenu trzeba przenieść na własny backend.
4. Połącz konto i najpierw wykonaj wyłącznie **Sprawdź zmiany**. Zweryfikuj plan oraz utworzony backup, zanim zatwierdzisz pierwszą wysyłkę.

Bez prawdziwego `MAL Client ID`, zgodnego redirect URI i zgody konta nie da się przetestować końcowej wymiany tokenów ani rzeczywistego zapisu w API. Kod nie wykonuje synchronizacji w tle i nigdy nie wysyła danych bez kliknięcia przez użytkownika.

## Moduł integracji katalogów anime

Kod znajduje się w `AnimeVault/Services/AnimeAPI/` i jest podzielony według odpowiedzialności:

```text
AnimeAPI/
├── UnifiedAnime.swift             # wspólny, Codable model odpowiedzi
├── AnimeProvider.swift            # protokół każdego źródła
├── AnimeProviderService.swift     # registry, aggregateSearch i deduplikacja
├── HTTPClient.swift               # timeout, retry/backoff, cache TTL
├── AnimeAPIConfiguration.swift    # konfiguracja ENV
├── AnimeAPIError.swift            # typowane błędy
├── MALProvider.swift              # official MAL REST v2
├── MALOAuthPKCE.swift             # osobny OAuth2/PKCE dla przyszłej listy użytkownika
├── AniListProvider.swift          # publiczne GraphQL
├── JikanProvider.swift            # publiczne REST v4
└── KitsuProvider.swift            # publiczne JSON:API
```

`UnifiedAnime` ma jednolity kontrakt: `id`, `source` (`mal`, `anilist`, `jikan`, `kitsu`), tytuły, opis, odcinki, status, ocenę, gatunki, obraz, banner, URL, daty, studia i materiał źródłowy. Dodatkowo zachowuje `malID`, typ, romaji, tematy i rok — są potrzebne interfejsowi oraz eksportowi MAL.

### Konfiguracja ENV

W Xcode otwórz **Product → Scheme → Edit Scheme → Run → Arguments** i dodaj wyłącznie potrzebne wpisy:

```text
MAL_CLIENT_ID=
MAL_CLIENT_SECRET=
MAL_REDIRECT_URI=
ANILIST_CLIENT_ID=
ANILIST_CLIENT_SECRET=
KITSU_CLIENT_ID=
KITSU_CLIENT_SECRET=
```

Katalogowe odczyty AniList, Jikan i Kitsu działają anonimowo. Official MAL wymaga `MAL_CLIENT_ID` nawet do katalogu. `MAL_CLIENT_SECRET`, jak każdy sekret w aplikacji desktopowej, nie powinien być wkompilowany w binarkę produkcyjną; moduł `MALOAuthPKCE` przygotowuje URL autoryzacji i żądanie wymiany kodu dla późniejszego, bezpieczniejszego przepływu OAuth/PKCE.

### Użycie w Swift

```swift
let service = AnimeProviderService.shared

// Pojedyncze źródło
let anime = try await service.searchAnime(query: "naruto", source: .anilist, limit: 10)
let details = try await service.getAnimeDetails(id: "20", source: .anilist)

// Równolegle: MAL + AniList + Jikan + Kitsu.
// Błąd jednego źródła jest w `failures`, wyniki pozostałych zostają zachowane.
let aggregate = await service.aggregateSearch(query: "naruto", limit: 10)
print(aggregate.anime)
print(aggregate.failures)
```

Przykładowe odpowiedzi z każdego adaptera są mapowane do tego samego kształtu:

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

`AnimeHTTPClient` ustawia 20-sekundowy timeout, przechowuje odpowiedzi katalogowe w pamięci przez TTL (domyślnie 120 s) i ponawia żądania `429` oraz `5xx` z wykładniczym backoffem oraz obsługą `Retry-After`. Błędy 404, tokenu 401/403, limitu, timeoutu, dekodowania i niedostępności są zwracane jako `AnimeAPIError`.

### Minimalny endpoint backendowy (opcjonalny)

Aplikacja macOS nie wystawia HTTP API, ale ten sam moduł można włączyć do targetu Vapor. Poniżej minimalny endpoint `GET /api/anime/search?q=naruto&source=anilist`:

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

### Decyzje architektoniczne

- **MAL**: oficjalne źródło i właściwy wybór dla danych/list użytkownika po OAuth2.
- **AniList**: najlepsze do elastycznych, oszczędnych zapytań GraphQL; publiczny katalog nie wymaga tokenu.
- **Jikan**: prosty publiczny REST, ale nieoficjalny i tylko do odczytu.
- **Kitsu**: dodatkowy katalog JSON:API, przydatny do poszerzania wyników.
- Provider implementuje jedynie `AnimeProvider`; mapowanie formatu zewnętrznego pozostaje wewnątrz jego pliku, a zachowania sieciowe są wspólne w `AnimeHTTPClient`.

Aby dodać nowe źródło, utwórz typ zgodny z `AnimeProvider`, przemapuj jego DTO na `UnifiedAnime`, a następnie zarejestruj go w słowniku `AnimeProviderService`. Dzięki temu wyszukiwanie pojedynczego źródła, agregacja, retry i deduplikacja nie wymagają zmian.
