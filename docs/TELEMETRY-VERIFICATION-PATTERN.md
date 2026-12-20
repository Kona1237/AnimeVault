# AnimeVault · telemetria lokalna i odbiór

[Skill odbiorowy](../.agents/skills/verify-animevault/SKILL.md) uruchamia `python3 -B android/verification/verify.py`. Raport JSON w `android/.verification/verify-animevault.json` zawiera status, czas w ms i szczegóły każdej kontroli. Każdy przebieg wymusza wykonanie testu JVM i korzysta z nowego katalogu. Brak pliku, błąd procesu, brak wymaganej obserwacji albo nieznane pole powodują FAIL. Test negatywny modyfikuje wyłącznie tymczasową kopię.

## Pokrycie

| Przepływ Androida | Zdarzenie | Test i granica dowodu |
|---|---|---|
| MainActivity, inicjalizacja VaultServices | START | eventVocabularyAndFlush, kompilacja Activity |
| LocalVaultRepository, odczyt, migracja i zapis | READ, SAVE | libraryRoundTrip zapisuje, zmienia ocenę i otwiera ponownie. Uszkodzony JSON powoduje READ ERROR |
| Indeks i aktywne filtry, oceny | SEARCH, FILTER | libraryRoundTrip sprawdza trafienie i wykluczenie, LibrarySearchEngineTest |
| Wybór szczegółów w Compose | OPEN | libraryRoundTrip wywołuje tę samą funkcję resolveForOpen co ekran |
| Edycja i kolejka | EDIT, SAVE | eventVocabularyAndFlush i RepositoryParityTest, zapis E2E |
| Parowanie, praca okresowa i ręczna synchronizacja | PAIR, SYNC | eventVocabularyAndFlush, privacyAndRotation, HubSyncEmpiricalTest i RustHubLoopbackTest |
| Sprawdzenie i pobranie wydania | UPDATE | eventVocabularyAndFlush, UpdateVerifierTest |
| Wyszukiwanie katalogowe | CATALOG | eventVocabularyAndFlush, CatalogBatchTest |
| Wybranie kalendarza i rekomendacji, odświeżanie rankingu | CALENDAR, RECOMMENDATIONS | eventVocabularyAndFlush, AndroidWaveA3Test i BacklogResetTest |
| Próbkowanie, przeciążenie, zamykanie | SAMPLE, dropped | boundedQueueAndShortSession, eventVocabularyAndFlush |
| Rotacja, prywatność i niedostępny katalog | wszystkie | privacyAndRotation, storageFailureIsIsolated, Rust ffi_schema i testy CLI |

Test słownika zdarzeń wywołuje interfejs telemetrii bezpośrednio. Testy funkcjonalne poza libraryRoundTrip nie potwierdzają emisji z ekranów na urządzeniu. Weryfikacja obejmuje klienta Android w tym repozytorium. Swift i serwer w osobnym checkoutcie pozostają poza wdrożeniem.

## Zapis i ochrona

Pliki prywatne aplikacji w `filesDir/telemetry` (0700), `events.jsonl`, `events.1.jsonl`, `events.2.jsonl` (0600), każdy do 512 KiB. Pojedynczy konsument zapisuje i zamyka plik po każdym wierszu. Producent oddaje do kolejki 256 miejsc jedynie typ wyliczeniowy zdarzenia i błędu, czas UTC i nieujemny czas trwania. Brak wejścia dla map, tekstów i wyjątków. Zapis odbywa się poza wątkiem UI. Nadmiar oraz błędy zapisu zwiększają dropped do kolejnego udanego zapisu. Brak eksportu sieciowego.

Wiersz ma ts UTC, event, module android, status OK lub ERROR, error_code NONE, IO, INVALID lub UNEXPECTED, duration_ms, cpu_ms, peak_rss w bajtach, dropped i losowy session_id UUIDv4. Rust sprawdza zamknięty schemat, również duplikaty pól, przez CLI i FFI. Android mierzy czas CPU procesu w ms i VmHWM z KiB × 1024. Pierwsze zdarzenie wyzwala próbkę, kolejne odświeżenie po 30 s lub SAMPLE. Niedostępny pomiar pozostawia poprzednią wartość, początkowo zero. Test JVM korzysta z Duration.toMillis i maksimum obserwowanego RSS z ps w KiB × 1024 również na macOS. Wartości ru_maxrss z getrusage na macOS byłyby już w bajtach. Weryfikator ich nie używa.

onStop inicjuje asynchroniczny flush przez SAMPLE, onDestroy zamyka przyjmowanie i zleca opróżnienie kolejki. Test czeka na zakończenie konsumenta. Wymuszone zabicie procesu przez system może utracić końcówkę. Próba z interwałem 10 ms kontroluje również krótką sesję. Test prywatności wstrzykuje syntetyczny adres, token, ścieżkę i nazwę hosta, następnie czyta wszystkie generacje po każdej partii, zanim następna może usunąć dowód.
