# AnimeVault · radar technologii · 20.12.2026

## Tabela rekomendacji

Okno 20.06–20.12.2026. Punktem odniesienia jest Android z b749904, minSdk 26, compileSdk 35, Kotlin i Compose BOM 2024.12.01. Daty GitHub oznaczają publikację wydania, daty HF ostatnią zmianę repozytorium. Ocena dotyczy dopuszczenia do izolowanej próby. Nie zmieniono aplikacji ani nie pobrano wag. Lokalny skill project-tool-radar był niedostępny. Zastosowano pięć bramek według wzorca z pozostałych radarów.

| Priorytet i źródło | Co rozwiązuje i jak sprawdzić | O/V/L/N/R | Werdykt |
|---|---|---|---|
| 1. [Coil 3.7.0](https://github.com/coil-kt/coil/releases/tag/3.7.0), 08.12, a7147acee6eb | Migracja z coil-compose 2.7.0 w VaultMedia.kt. Sprawdzić kompatybilność metadanych Kotlin, BOM i SDK przed zmianą kodu. Osobny moduł sieciowy tylko z dotychczasową kontrolą URL. | P/P/P/W/P | **WARN**. Sprawdzić przekierowania i brak żądań w trybie offline. |
| 2. [IBM Granite 97M multilingual r2](https://huggingface.co/ibm-granite/granite-embedding-97m-multilingual-r2/tree/d0638e6c9b1f30388df3fd3187951b547c422883), 02.12 oraz [ONNX INT8](https://huggingface.co/onnx-community/granite-embedding-97m-multilingual-r2-ONNX/tree/536a9f241cb3f02a9c5995a1e708c784bd274859), 21.06 | PL, EN i JA. Porównać CLS dla opisu z wektorami dozwolonych tagów oraz zapytania z opisami. Wariant społecznościowy 97 858 099 B. Nie mylić z plikiem AVX2 producenta. | W/W/W/P/P | **WARN**. Wymaga porównania z modelem IBM i sprawdzenia grafu. |
| 3. [ONNX Runtime Android 1.32.0](https://github.com/microsoft/onnxruntime/releases/tag/v1.32.0), 13.11, fab30a46491a | Wspólny lokalny runtime dla tagów i wyszukiwania. Zacząć od CPU i jednej sesji poza głównym wątkiem. Sprawdzić rozmiar arm64 i zgodność stron pamięci 16 KiB. | P/P/W/P/P | **WARN**. Natywny parser, ograniczyć wejścia i operatory. |
| 4. [Media3 ExoPlayer 1.11.1](https://github.com/androidx/media/releases/tag/1.11.1), 11.09, 8c6678b657ed | Opcjonalny ekran Compose dla własnego MP4 i dozwolonych strumieni HLS. HLS wymaga osobnego modułu tej samej wersji i osobnego skanu. | P/P/W/W/P | **WARN**. Zablokować obce hosty segmentów i kluczy. **BLOCK** dla przechwytywania strumieni YouTube. |
| 5. [SQLite Vector 1.2.0](https://github.com/sqliteai/sqlite-vector/releases/tag/1.2.0), 01.11, 00c2ccece368 | Odtwarzalny indeks offline obok biblioteki, tylko jeśli liniowe wyszukiwanie okaże się za wolne. Wydanie naprawia trzy błędy bezpieczeństwa pamięci. | P/P/W/P/P | **WARN**. Natywne rozszerzenie tylko z aplikacji. **BLOCK** dla ładowania z pamięci współdzielonej. |

## Do Not Reinvent

- LibrarySearchEngine.kt zachowuje pierwszeństwo dokładnych tytułów, aliasów i filtrów. Wektory mogą jedynie porządkować pozostałe wyniki. Tagi pozostają sugestiami. Brak modelu nie może blokować biblioteki.
- LocalVaultRepository.kt pozostaje źródłem prawdy. Nie migrować postępów do bazy wektorowej. Najpierw porównać liniowy iloczyn skalarny i wbudowane SQLite FTS na odtwarzalnym indeksie. Kluczem przebudowy są wersje katalogu, tokenizera i modelu.
- Zachować kontrolę adresów, cache okładek i ACTION_VIEW dla YouTube w VaultMedia.kt. Nie implementować własnego demultipleksera, pobierania z YouTube ani obchodzenia DRM. Do testów wideo użyć wyłącznie materiałów z prawami do odtwarzania.
- Zachować obecne JSONL i testy PII. Nie zapisywać zapytań, URL, tytułów, wektorów ani rozpoznanych tagów w logach.

## Checklista bezpieczeństwa

P = PASS, W = WARN, B = BLOCK. Najgorsza bramka decyduje. PASS pojedynczej kontroli nie jest zgodą na wdrożenie.

1. **O — pochodzenie.** Sprawdzono cztery tagi GitHub i identyfikatory rewizji HF. GitHub potwierdził podpis commita ONNX Runtime. Dla pozostałych trzech commitów nie potwierdził podpisu. P oznacza potwierdzoną zgodność projektu, wersji i dostępności POM. Przed instalacją wymagać sum artefaktów w Gradle i blokady zależności. Dla INT8 SHA-256 z metadanych LFS wynosi `704c1ebca5fbb7cd83ced41827658ac4c9990c64f7f2874d22b78044e5022e22`. Niezgodność pobranych bajtów oznacza BLOCK.
2. **V — podatności.** 20.12 zapytania OSV Maven dla `io.coil-kt.coil3:coil-compose:3.7.0`, `androidx.media3:media3-exoplayer:1.11.1`, `com.microsoft.onnxruntime:onnxruntime-android:1.32.0` i `ai.sqlite:vector:1.2.0` zwróciły po 0 wpisów. POM wszystkich czterech zwrócił HTTP 200. Publiczne advisories czterech repozytoriów GitHub bez wpisów. Przed integracją ponowić dla pełnego grafu zależności, AAR, ABI i bibliotek natywnych. OSV Maven nie obejmuje wag.
3. **L — ładowanie.** Bez zdalnego kodu, pickle, skryptów instalacyjnych z kart modeli i dynamicznych rozszerzeń użytkownika. Zweryfikować ONNX, referencje do zewnętrznych plików, limity wymiarów i RAM. Złośliwy plik ma zakończyć próbę bez nadpisania działającego indeksu.
4. **N — sieć.** Test bez sieci dla bazy i AI. Dla mediów wyłącznie HTTPS, jawna lista hostów po każdym przekierowaniu, również dla HLS. Bez ciasteczek i poświadczeń Huba. Przepływ danych poza listą oznacza BLOCK. Kontrola runtime sieci pozostaje do wykonania.
5. **R — prawa.** Deklarowane licencje Apache-2.0 dla Coil, Media3, SQLite Vector i obu kart Granite, MIT dla ONNX Runtime. Przed dystrybucją sprawdzić NOTICE, zależności, tokenizer oraz odrębne prawa do treści i okładek. Brak praw do materiału oznacza BLOCK.

## Faza 0 Bake-off

Próby zaplanowane, wyników wydajności jeszcze nie ma. Każdy wariant osobno wobec b749904 na identycznych danych syntetycznych, bez prywatnej biblioteki. Zamrozić wejścia, urządzenie, wersje i sumy. Wykonać trzy serie po rozgrzewce. Raportować medianę, p95, szczyt RSS, zmianę rozmiaru APK i liczbę błędów.

| Próba | Dane i warunek przejścia |
|---|---|
| Coil 2.7 → 3.7 | 100 okładek, dwa przewinięcia i powtórzenie offline. Zero żądań offline i poza listą, 100% dostępnych wpisów cache z kontrolnego zbioru, p95 czasu klatki najwyżej +5%. |
| Granite + ORT | 90 zapytań po 30 PL/EN/JA, 100 opisów z ręcznie przypisanymi tagami. Zachować wszystkie dokładne trafienia i filtry. Wymagać +5 pp Recall@10 na parafrazach, macro-F1 tagów ≥0,75 i p95 ≤200 ms na ciepło. Bez modelu musi wrócić wyszukiwanie leksykalne. |
| Indeks lokalny | 30 tys. syntetycznych rekordów. Zmierzyć rozmiar, czas odbudowy po przerwaniu i p95 dla 100 zapytań. Rozszerzenie dopiero przy ≥20% spadku p95 względem liniowego rankingu i Recall@10 ≥0,99 względem dokładnych wyników wektorowych. |
| Media3 | 10 MP4 i 10 HLS, utrata sieci, błędny manifest i obcy segment. 20/20 poprawnych startów, zero wyjść poza listę, kontrolowany błąd bez zapętlenia. Bez legalnego źródła pozostać przy ACTION_VIEW. |

Po każdej zmianie wymagane 9/9 weryfikatora dwa razy, ujemna próba z kodem 1, pełny Debug i Release bez pominięć. Progi wydajności są lokalnymi kryteriami eksperymentu. Nie stanowią deklaracji producentów.
