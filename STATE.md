# Android · praca lokalna

Start od ca19950, Codex 18%. Przed każdym etapem odczyt tygodniowy. Przy 65% ostrzeżenie tutaj, przy 70% zapis także w QUEUE.md i STOP. Bez publikacji.

Etap 1. Katalog lokalny działał dopiero po próbie sieciowej. Dodajemy jawny wybór źródła w arkuszu, domyślnie pozostaje tryb automatyczny. Używamy istniejącego katalogu i mechanizmu zapisu. Nie zmieniamy formatu danych. Ograniczenie ruchu dotyczy wyszukiwania i miniaturek w arkuszu, nie globalnej synchronizacji aplikacji.

Etap 1 DONE w zakresie Android JVM. Tryb „Tylko katalog offline” zachowuje wybór przy zmianie źródła, usuwa stare wyniki, pomija zewnętrzne wyszukiwanie i nie tworzy Cover w wierszach arkusza. Zdarzenie CATALOG pozostaje włączone. Reset po zamknięciu arkusza jest celowy.

OfflineCatalogFlowTest 3/3 w obu wariantach. Partia kontrolna z prawdziwego TSV — 1 odczyt, 0 wywołań zewnętrznego wyszukiwania, 2 unikalne rekordy po ponownym otwarciu, 0 duplikatów po ponowieniu. Osobno 10/10 syntetycznych aliasów bez indeksu okładek. Kontrola ścieżki automatycznej i limitu 11 tytułów. Brak pomiaru ruchu całego urządzenia i testu dotykowego.

Gradle offline test :app:assembleDebug :app:lintDebug PASS. Debug i Release po 180/180 bez pominięć. Lint 0 błędów, 5 ostrzeżeń i 2 informacje. Test negatywny potwierdził exit 1. Dwa raporty 9/9 w android/.verification/check-{1,2}.json. Codex 18% na końcu. Następny etap — indeks fragmentów i pomiar 100 zapytań.

PYTANIA_DO_HAU: brak

## Etap 2 · DONE · 20.12.2026

Codex 19% przed i po. Lokalna gałąź local/android-product. Pozostaje włączona telemetria CATALOG. Nie zmieniano PR ani gałęzi publicznych.

Rust generuje AVC1 z 29 392 rekordów. Indeks ma 1 175 692 B i zajmuje 878 580 B w APK Debug. SHA-256 `b998642fd4f40590ff2bde267fc5a10bf3c748c91a9023dc99bd0933ab53b92b`. Polecenie regeneracji w android/README.md. Test Rust wymaga bajtowej zgodności z TSV. CRC32 wykrywa przypadkowe uszkodzenia i niezgodność źródła, nie uwierzytelnia danych.

Arkusz ładuje TSV i indeks leniwie przy pierwszym lokalnym wyszukiwaniu. Oba pozostają w pamięci na czas otwarcia arkusza. Indeks filtruje kandydatów przez trójki znaków ASCII, kana i podstawowych ideogramów CJK. Pozostałe znaki weryfikuje pełny tekst. Bez poprawnego indeksu aplikacja przeszukuje TSV. Priorytet dokładnego tytułu przed dokładnym aliasem. Przy braku dokładnych trafień fragment od 3 punktów kodowych, tytuł przed aliasem, limit 12. Linki MAL pozostają dokładne.

- JVM Debug i Release po 185/185, po 0 pominięć. Rust 5/5, w tym 2 testy indeksu. Test negatywny exit 1 i dwa verify.sh 9/9. Debug APK zbudowany. Lint Debug i Release po 0 błędów, 5 ostrzeżeń i 2 informacje.
- Sprawdzono przesunięcia UTF-8 i maski wszystkich 244 466 nazw i aliasów. Porównanie wyników z wcześniejszym wyszukiwaniem dokładnym 100/100. Porównanie kolejności z niezależnym pełnym skanem dla 75 fragmentów ASCII i 25 japońskich 100/100 w obu wariantach. Testy braku, złej wersji, obcego TSV i uszkodzenia indeksu, awarii sieci oraz jawnego trybu offline PASS.
- Po 10 zapytaniach rozgrzewających zmierzono 100 wyszukiwań w pamięci. Debug p50 3,399 ms, p95 7,174 ms. Release p50 3,468 ms, p95 7,390 ms. Próg 200 ms. Wyniki w system-out pliku TEST-pl.jankonkol.animevault.CatalogIndexTest.xml w katalogach testów Gradle. Pomiar hosta JVM bez otwarcia plików, wzbogacania okładek, renderowania i urządzenia. Nie jest to pomiar reakcji UI.

Następny otwarty etap 3 — sterowanie cache okładek i odbiór po restarcie.
PYTANIA_DO_HAU: brak

## 3 · DONE · lokalna pamięć okładek

Codex 20 → 21%. Ustawienia zawierają trwały tryb tylko cache, zajętość, limit 64 MiB i czyszczenie z potwierdzeniem. Pierwsza próba z samym CachePolicy nie wymusiła odczytu z dysku. Tryb offline teraz otwiera snapshot bezpośrednio, pomija alternatywne pobieranie i odcina transport. Zdarzenie COVER_CACHE w dozwolonym schemacie Kotlin i Rust.

AnimeVault_API37, izolowany Debug -PavLab=true. Dwa wywołania am instrument -w -e class pl.jankonkol.animevault.OfflineCoversTest#testSeed i #testReopen dla pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner. 100 syntetycznych PNG z kontrolowanego transportu, po restarcie 100/100 DISK, brakujący URL bez pobrania, 0 wywołań transportu, po czyszczeniu 0 B i zachowany plik kontrolny. Bez prywatnej biblioteki.

Android 185/185 Debug i Release. Lint oba 0 błędów, 6 ostrzeżeń (w tym sugestia UseKtx). Rust 5/5, negatywny exit 1 i dwa verify.sh 9/9. Raporty android/.verification/covers. Skan drzewa przed commitem i historii po nim.

## 4 · DONE · odtwarzacz Media3

Start 21%. W ustawieniach bezpośrednie URL HTTPS do MP4 i HLS ze storage.googleapis.com lub test-streams.mux.dev. YouTube nadal zewnętrzny. Ta sama domena dla playlisty i wszystkich pobrań, przekierowania wyłączone. Wybrano Media3 1.8.0, bo 1.11.1 wymaga compileSdk 36. PLAYBACK zapisuje czas do pierwszej klatki lub błąd bez URL.

Odtwarzanie próby: android/verification/player-fixtures.sh tworzy 10 własnych klipów i 10 playlist. W android/ wykonać ./gradlew -PavLab=true :app:assembleDebug :app:assembleDebugAndroidTest, zainstalować oba debug APK na izolowanym AVD, uruchomić am instrument -w -e class pl.jankonkol.animevault.PlayerFlowTest pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner. Testowy transport podmienia materiał dopiero za kontrolą hosta, wyłącznie w lab. API 37 PASS 3/3 w 23,822 s. 20/20 startów z wyrenderowaną klatką i postępem, obcy segment zablokowany przed transportem, rzeczywisty obrót z pauzą na 2200 ±100 ms i wznowienie >2500 ms. Bez testu internetowego CDN.

Debug i Release po 186/186. Lint oba 0 błędów i 6 ostrzeżeń. Rust 5/5, negatywny exit 1 i dwa verify.sh 9/9. Raporty android/.verification/media. Gitleaks etapu 3 drzewo i historia 0/0. Dodano etapy 6–8.

## 5 · DONE · wznowienie po przerwaniu wysyłki

Codex 21% na wejściu. Po instalacji obu APK lab z etapu 4 ustawić ANDROID_SERIAL własnego AnimeVault_API37 i wykonać android/verification/journey.sh. Skrypt nie akceptuje sprzętu fizycznego. Każda próba ma własny katalog i dwa oddzielne PID. W pierwszej serii po dwóch przejściach nie potwierdzono zdarzenia ERROR przed zakończeniem zapisu. Test czeka teraz na LocalEvents.await() po stop(). Nowa seria android/.verification/journey.PizhVBmQ dała 3/3 kolejno, 6/6 faz. AVD wyłączony.

Próba obejmuje wyszukanie fragmentu offline, dodanie, postęp, błąd transportu podczas POST, restart procesu, ponowienie identycznych bajtów AVS1, konkurencyjne zmiany dwóch repozytoriów i ponowny odczyt. W obu repozytoriach dokładnie 1 wpis, postęp 3, ocena 8, 0 zmian oczekujących. JSONL z obu faz potwierdza SYNC ERROR i OK bez wstrzykniętych znaczników. Produkcyjne Android HubSyncClient i repozytorium, testowe połączenie HTTP w pamięci, syntetyczny Hub i dane. Nie weryfikowano fizycznego odłączenia sieci, produkcyjnego serwera ani gestów UI.

Android 186/186 Debug i Release, po 0 pominięć. Lint oba 0 błędów, 6 ostrzeżeń. Rust 5/5, negatywny exit 1 i dwa verify.sh 9/9. Raporty android/.verification/journey. Etapy 3 i 4 Gitleaks 0/0. Następny etap 6 — wyjaśnialny ranking i ustawienia preferencji. PYTANIA_DO_HAU: brak

## 6 · DONE · preferencje i uzasadnienie rankingu

Codex 21 → 22%. Wagi gatunków i tagów od −2 do +2 dają po 5 punktów za stopień. Rust przez JNI stabilnie sortuje tylko aktualną stronę. Brak aktywnych dopasowań zachowuje kolejność Huba. Na karcie pozostaje procent Huba oraz osobny wkład preferencji. Tagi z AVK po MAL ID, reset nie usuwa ocen. Konfiguracja NDK i Cargo w android/README.md.

DiscoveryJourneyTest 50/50 kombinacji, 0 utraconych ocen po otwarciu repozytorium. API 37 DiscoveryRestartTest#testSave i #testRead 2/2 w różnych procesach lab, testowe SharedPreferences i rzeczywiste JNI ARM64. W APK potwierdzone 4 ABI. Android Debug i Release po 188/188, lint oba 0 błędów i 6 ostrzeżeń. Rust 5+1, negatywny exit 1 i dwa verify.sh 9/9. Raporty android/.verification/discovery.

## 7 · Kalendarz i alerty lokalne

Codex 22 → 23%. Po udanej synchronizacji z pobraniem Rust liczy nowe elementy zbiorów. Pierwsze pobranie jest ciche. Domyślnie wyłączone, trzy osobne kanały w ustawieniach Androida. Komunikat zawiera kategorię i liczbę zmian. Nie zawiera tytułów. Brak przypomnień zegarowych poza synchronizacją.

API 37 lab, NotificationJourneyTest 2/2. Na izolowanym repozytorium i syntetycznym transporcie AVS1 po inicjalizacji trzy synchronizacje dały trzy kanały i zero ponownych publikacji (te same postTime). Test pomija systemowe podsumowanie grupy. Po cofnięciu POST_NOTIFICATIONS zero aktywnych. AlertCalendarTest obejmuje oba przejścia DST Warszawy i zmianę dnia w Nowym Jorku. Test urządzenia wykrył starą bibliotekę JNI, dlatego preBuild jawnie wymaga discoveryAndroid. Bez zmian Huba.
Odbiór alerts-final — Debug i Release po 190/190, Rust 5+2, lint po 0 błędów i 6 ostrzeżeń, negatywny exit 1 i dwa verify.sh 9/9.

## 8 · Granite 97M multilingual r2 · lokalna biblioteka

Opcjonalny import dwóch plików o stałych sumach, bez automatycznych pobrań. Źródła i odtworzenie w android/README.md. Rewizja ONNX 536a9f241cb3f02a9c5995a1e708c784bd274859, INT8 SHA-256 704c1ebca5fbb7cd83ced41827658ac4c9990c64f7f2874d22b78044e5022e22, tokenizer 51947676cae1f991fa51c6b9a24e14ee5460e5f0b9f692f13bb3159829d1592a. ONNX checker PASS, standardowa domena, 0 inicjalizatorów zewnętrznych. Bez dystrybucji wag. Tryb tekstowy pozostaje domyślny. Semantyka rozszerza wyniki po filtrach wyłącznie w bibliotece z opisami. Katalog TSV z samymi tytułami i aliasami pozostaje tekstowy.

GraniteJourneyTest na AnimeVault_API37 ARM64, ORT 1.24.3 CPU. Zestaw 100 syntetycznych opisów po angielsku i 90 parafraz z jednym trafieniem referencyjnym każda. Recall@10 PL 28/30, EN 29/30, JA 30/30. Łącznie 96,67%, zwykły indeks 0/90, wspólne słowa w opisach 13/90 (1, 12, 0), przewaga 82,22 pp nad słowami. Ten ostatni wariant nie segmentuje japońskiego. Zachowana kolejność 100/100 wyszukiwań tytułów, błędny import odrzucony, po usunięciu modelu powrót do tekstu. Pierwsze otwarcie i indeksowanie 951 ms, p95 na ciepło 10,139 ms (86. obserwacja po sortowaniu). Pomiar nie obejmuje Compose ani prywatnych danych. Tagowanie i zgodność z pełnym modelem IBM poza zakresem. Dowód urządzenia z poprzedzającego końcowy lint wariantu, w którym kontrola wolnych bajtów korzystała z File zamiast StatFs.

Odbiór granite-final — Debug i Release po 193/193 bez pominięć, Rust 5+4, lint oba 0 błędów i 6 wcześniejszych ostrzeżeń. Negatywny verifier exit 1 i dwa verify.sh 9/9. Niepodpisany Release 129 818 049 B poniżej 128 MiB, bez plików modelu i danych testowych. Lokalna gałąź testowa zachowuje versionCode 11. Bez publikacji, PR i testu fizycznego telefonu. Codex 24%. Kolejka 9–11 otwarta, następna migracja okładek Coil.

## 9 · Migracja okładek do Coil 3

Codex 26% na starcie. Wariant 3.2.0 z Kotlin 2.1.21 pozostawia SDK 35. Katalog covers-v3 ma własny limit 64 MiB i nie modyfikuje katalogu 2.7. Wymaga jednorazowego zapełnienia. APK lab ARM64, AnimeVault_API37. Trzy procesy na wersję, p95 TOTAL_DURATION z dwóch przewinięć po rozgrzaniu w każdym procesie, porównanie median. Wersja bazowa 2.7 miała 194,436 / 276,726 / 195,705 ms. Pierwsza próba 3.2.0 dała 355,447 ms mediany i nie przeszła. Po pominięciu otwierania pliku dla zdekodowanych miniaturek w pamięci 117,028 / 146,725 / 58,653 ms, mediana 117,028 ms (−40,2%, limit +5%). Utracone callbacki bazowo 0/2/0, końcowo 0/1/0. Duży rozrzut, bez wniosków o płynności fizycznego telefonu. Zmieniła się też wersja kompilatora i zależności Compose.

OfflineCoversTest po restarcie 100/100 DISK, chybienie bez pobrania, obcy host odrzucony przed transportem, 0 żądań offline. Logi w android/.verification/coil-run.ujdNn34F, coil-run.7cyUMw6f i coil-run.1h5G8Arx. Pomiar powtarza android/verification/coil-migration.sh.
Odbiór coil-final — 193/193 Debug i Release, Rust 5+4, verify 2×9/9 i kontrolowany exit 1. Lint 0 błędów, 6/14 ostrzeżeń (8 informacji o dostępnych aktualizacjach AndroidX w Release). APK unsigned 129 883 625 B, CRC PASS. Codex 27%.

## 10 · Odporność odtwarzacza

Codex 27% na starcie. Jedno miejsce decyduje o ponowieniach. Media3 i OkHttp nie wykonują własnych dodatkowych prób odczytu po awarii. Rust przez JNI ogranicza automatyczne próby do dwóch (300 i 800 ms) na sesję do ręcznego restartu. Zatrzymanie ekranu anuluje oczekujące wywołania. Stan obejmuje pozycję, intencję odtwarzania i budżet. Zachowano ochronę hostów.

API 37 lab, android/.verification/player-recovery.aw7SEWCJ. PlayerRecoveryTest 5/5, w tym 10 MP4 i 10 HLS, przerwanie odtwarzania przy 2,4–3 s i wymuszone ponowne otwarcie z UnknownHostException. Po przywróceniu transportu bez ręcznego play/prepare uzyskano 20/20 automatycznych wznowień ±2 s z postępem pozycji i obrazem. Trwała awaria MP4 dokładnie 3 otwarcia. Wadliwy manifest i obcy segment po 1 otwarciu manifestu, 0 obcych otwarć transportu. PlayerFlowTest 3/3, w tym 20 startów i obrót. Syntetyczny transport, bez rozłączania sieci urządzenia. PlaybackRecoveryTest sprawdza klasy błędów i budżet.
Po oznaczeniu API Media3 jako UnstableApi odbiór media-final — Debug i Release po 195/195, Rust 5+5, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (6/14 ostrzeżeń). Release unsigned 129 884 057 B, CRC PASS.
Skan PII — usunięto z wejścia prefiks dodanej linii diff, który razem z adnotacją @androidx.media3 dawał fałszywy adres e-mail.

## 11 · Przenośna kopia biblioteki

Codex 28% na starcie. Jawny AVLIB01, 1–10 000 pozycji do 8 MiB JSON. Zawiera prywatne notatki, bez danych parowania, kluczy aplikacji, tożsamości klienta i pól dostawców. SHA-256 sprawdza integralność, nie tożsamość autora. Zapis przez systemowy wybór pliku. Podgląd bez zmian w repozytorium i oddzielne potwierdzenie. Import wyłącznie do nowego profilu bez pliku stanu i parowania. Kontrola pod blokadą synchronizacji i repozytorium. Jeden atomowy zapis, wpisy jako lokalne dodania do przyszłej synchronizacji.

PortableLibraryTest porównuje widok źródłowy po normalizacji statusów, ponieważ status automatyczny zależy od daty premiery. Pierwsze porównanie z surowym PLANNED wykazało zmianę na INTERESTED już przy otwarciu źródła. Dodano pola premiery i regresję przyszłej emisji. Zgodność 1000/1000, 500 ocen, ponowny eksport identyczny. Testy obejmują uszkodzenie, skrócenie, nadmiar bajtów, limit rozmiaru, złe oceny, duplikat ID, wyścig z edycją i błąd zapisu. Na API 37 PortableJourneyTest import i odczyt w różnych procesach lab 2/2, 1000 rekordów i identyczny eksport. Systemowy wybór pliku nie był klikany. Bez prywatnej biblioteki i Huba.
Odbiór portable-final — Debug i Release po 200/200, Rust 5+7, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (6/14 ostrzeżeń). Release unsigned 130 109 497 B, CRC PASS. Gitleaks drzewo i historia etapów 9–10 po 0/0. Otwarte 12–14, następne propozycje tagów z kontrolą użytkownika. Codex 28%. PYTANIA_DO_HAU: brak.

## 12 · Sugestie tagów po zatwierdzeniu

Codex 29% na starcie. Opcjonalny Granite klasyfikuje główny temat opisu w pięciu kategoriach. Użytkownik może odrzucić propozycję lub zapisać ją lokalnie. Brak automatycznej zmiany ręcznych tagów i kolejki. API 37 ARM64, granite-tags.sh, 100 niezależnie przygotowanych syntetycznych opisów po 10 PL i EN na kategorię. 81/100, macro-F1 0,805793 ≥ 0,75. Bez modelu brak propozycji. Stan biblioteki identyczny bajtowo po 100 predykcjach, po zatwierdzeniu zachowane tagi i ponowne otwarcie. Nie oceniano prywatnych opisów ani zachowania dla innych kategorii.
tags-final — Debug i Release po 201/201, Rust 5+7, lint 0 błędów (6/14 ostrzeżeń), negatywny exit 1 i dwa verify 9/9. Niepodpisany Release 130 109 497 B, CRC PASS.

## 13 · Trwały indeks semantyczny

Etap 13 DONE. Rust Release, 30 000 × 384, 100 pytań, Recall@10 1,0000, p95 5,6635 → 2,3992 ms (−57,6%), 47 545 530 B, budowa 1,349 s, otwarcie 270 ms. API 37 Granite 87/90, dokładne 100/100, p95 9,465 ms na 100 wpisach. Wznowienie z Keystore w 2 procesach PASS, 128 utrwalonych i odbudowa przerwanego wpisu. Debug i Release po 202/202, Rust 15 + osobny benchmark PASS, verify 2×9/9 i negatywny exit 1, lint 0 błędów (6/14 ostrzeżeń), APK 130384689 B. Limit 30% (start 29%).

## 14 · Bezpieczny transfer i uzgodnienie

Nowy telefon otrzymuje własną tożsamość. Plik AVLIB02 chroni AES-256-GCM z niezależnym hasłem. Dane parowania są poza kopią i wymagają osobnego zapisu z Android Keystore. Jawny AVLIB01 jest odrzucany z zewnątrz. Zwykła lokalna baza biblioteki zachowuje dotychczasowy format w prywatnym katalogu aplikacji. Zatwierdzenie dotyczy bieżącej migawki, a do tego momentu kolejka jest wstrzymana bez ponowień. Przy kolizji użytkownik wybiera wersję, jedyna ocena pozostaje zachowana. Sprzeczne klucze blokują wysyłkę.

API 37, dwa izolowane repozytoria klienta w pakiecie lab na jednym AVD, testowy transport z AVS1. Wśród 1000 wpisów 950 kolizji, 50 nowych, 0 wysyłek przed zatwierdzeniem, 6 paczek po wyborze, trzy rundy obu klientów. Po każdej rundzie 1000 unikalnych MAL ID, 0 utraconych ocen względem wyboru, nowy identyfikator potwierdzony w kopercie. Ponowne otwarcie sprawdzone w osobnym procesie. Fizyczne telefony, systemowy selektor i produkcyjny Hub poza próbą. Gitleaks etapów 12 i 13 po 0/0. Otwarte 15–17, następny etap obejmuje propozycje wielu tagów.
Odbiór migration-approved — Debug i Release po 209/209, Rust 5+11, benchmark z etapu 13 osobno, lint 0 błędów (6/14 ostrzeżeń), verify 2×9/9 i kontrolowany exit 1, niepodpisany Release 130 463 569 B, CRC PASS. portable-sync.sh 3/3. Codex 30% (start 29%). PYTANIA_DO_HAU: brak.

## 15 · Wiele tematów Granite

API 37 ARM64, Granite INT8 i słownik PL/EN. Próg cosinusowy 0,30 z dodatkową przesłanką leksykalną ogranicza wymuszone trafienia spoza słownika. Zamrożony zbiór syntetyczny multi.tsv, 150 opisów z dwoma i 150 z trzema tematami, 100 spoza słownika, po połowie PL i EN. Macro-F1 0,868669 (wymagane 0,78), 583/750 etykiet, 0/100 fałszywych podpowiedzi poza słownikiem. Brak zapisu przed zgodą, po zatwierdzeniu tylko wybrany tag obok ręcznego. Najsłabsza kategoria to gotowanie (89/150). Wynik dotyczy syntetycznych kombinacji, bez oceny na prywatnej bibliotece.
multi15-final — Debug i Release po 210/210, Rust 5+12, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (6/14 ostrzeżeń), APK Release 130526657 B, CRC PASS. Codex 31% na starcie.

## 16 · Indeks w tle

Granite i WorkManager, jeden indeks na instalację. Dzienny harmonogram wymaga ładowania. API 37 ARM64, 384 wpisy z prawdziwym Granite, postęp 256, pauza, anulowanie zadania przez WorkManager, zamknięcie modelu i wznowienie, wyszukiwanie tekstowe i semantyczne po otwarciu PASS. Włączono i wyłączono harmonogram, bez czekania do następnej doby. Rust potwierdził identyczność ID, odcisków tekstu i 384 współrzędnych każdego z 30 000 rekordów po pięciu restartach względem osobnej budowy. JVM z JNI, 30 000 unikalnych wywołań kodera testowego, 0 powtórzeń, 5/5 wyszukiwań podczas pracy, symulacja braku miejsca przed obliczeniami PASS. Gitleaks 15 po 0/0. Codex na starcie etapu 32%.
index16-storage — Debug i Release po 211/211, Rust 5+13, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (6/14 ostrzeżeń), APK Release 130526657 B, CRC PASS. Po zmianie na StatFs ponownie potwierdzono działanie WorkManagera i pauzy.

## 17 · Migracja przez selektor Androida

Dwie osobne instalacje debug source.lab i target.lab na tym samym emulatorze API 37. W obu produkcyjny ekran PortableSettings i systemowy DocumentsUI. Przygotowanie saf.OWwxE3Fw, zapis AVLIB02 w Pobranych, anulowanie (saf.NIa33JpO) i błędne hasło (saf.6LARsAFm) pozostawiły profil pusty. Poprawny podgląd 1000/1000 i przywrócenie potwierdzone. saf.aQfwiTi3 — po trzech synchronizacjach syntetycznego Huba 1000/1000 ocen, 2000/2000 ręcznych tagów z rangami, 1/1 zatwierdzony tag Granite, język i dwie wagi zgodne. Po wymuszonej awarii pierwszego POST ponowienie identyczne bajtowo. Brak danych parowania w kopii. Emulator wyłączony. Nie sprawdzano dwóch fizycznych telefonów ani rzeczywistej sieci. Nowy klient odczytuje poprzednie kopie AVLIB02. Rozszerzony eksport wymaga nowego klienta. Gitleaks 16 po 0/0. Otwarte 18–20. Codex na starcie etapu 32%.
saf17-final — Debug i Release po 216/216, Rust 5+15, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (6/14 ostrzeżeń), APK Release 130602929 B, CRC PASS. Codex 33% (start 31%). PYTANIA_DO_HAU: brak.

## 18 · Ranking hybrydowy i SQLite FTS4

Start 33%. Test HybridSearchTest z hybrid-search.QoelkPPh na API 37 ARM64, 30 000 syntetycznych wpisów, 40 rozgrzewek i 1000 przeplatanych par pomiarów (500 tytułów, 500 aliasów). Trafienia dokładne na pierwszym miejscu 1000/1000, pełny zbiór wyników obu metod 1000/1000, poza filtrami 0. Fragment wewnątrz słowa zachowany. P95 tekst 7,727 ms, hybryda 7,359 ms wobec progu 200 ms. Wstępnie 7,035 i 7,254 ms, więc brak podstaw do ogłaszania przyspieszenia. Ranking jest opcją dla trafności. Bez SQLite pozostaje dotychczasowe wyszukiwanie.
hybrid18-final — Debug i Release po 217/217, Rust 5+16, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (7/15 ostrzeżeń, nowa sugestia KTX dla transakcji), APK Release 130662993 B, CRC PASS. Codex 34%.

## 19 · Okładki na później

API 37, cover-prefetch.YnxwvVAN. Po pauzie przy 71 pobraniach wznowienie zakończyło się po łącznie 500 żądaniach. W nowym procesie Coil zwrócił 500/500 miniatur z dysku (81 000 B), brakująca 501. nie wywołała połączenia, licznik offline 0. Próg 1 KiB i wymuszona eksmisja LRU w 2 KiB zachowały bajty stanu oraz wszystkie 501 wpisów. Próba używa podstawionego transportu i warunku dostępności sieci, nie potwierdza fizycznego przełączenia Wi-Fi na dane komórkowe. W aplikacji jedna kolejka WorkManager, anulowanie przy utracie zweryfikowanego Wi-Fi, próg wspólnego cache 16/32/64 MiB.
covers19-final — Debug i Release po 218/218, Rust 5+17, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (7/15 ostrzeżeń), APK Release 130682353 B, CRC PASS. Codex 35%.

## 20 · Media3, język i napisy WebVTT

API 37 ARM64, player-tracks.cG0CKnlD, 2/2. Na dwóch syntetycznych próbkach z tonami PL/EN przeprowadzono po 10 obrotów dla MP4 i HLS. 20/20 wznowień, maksymalne odchylenie 18 ms (limit 2000 ms), wybrane audio i treść aktywnego WebVTT zgodne przed i po, wyłączenie tekstu skuteczne. Obce adresy WebVTT odrzucone przed transportem, 0 obcych otwarć. Preferencje językowe trwałe, pozycja i pauza w stanie aktywności. Bez próby ręcznego zamknięcia i ponownego otwarcia procesu, bez oceny słuchowej. Regresje player-recovery.lXt0nsbv 5/5 + 3/3, w tym 20 kontrolowanych utrat sieci i 20 zwykłych startów. AVD wyłączony przez T3. Kolejka 21–23 uzupełniona. Następny etap łączy FTS i Granite.
tracks20-final — Debug i Release po 219/219, Rust 5+17 (osobny benchmark pominięty), verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (8/16 ostrzeżeń, nowa sugestia String.toUri), APK Release bez podpisu 130698737 B, CRC PASS. Codex 35% (start 33%). PYTANIA_DO_HAU: brak.

## 21 · FTS i Granite

Start 35%. Przed pomiarem ustalam 30 000 syntetycznych rekordów, 1000 prób dokładnych (połowa aliasów), 100 angielskich parafraz z jednym docelowym ID na zapytanie. Dwa osobne p95 po rozgrzaniu, od zapytania do gotowej listy bez opóźnienia klawiatury i budowy indeksu. Przy dokładnym tytule oszczędzamy inferencję. W pozostałych przypadkach priorytet ma początek słowa, potem Granite, następnie pozostałe fragmenty.
Pierwsza próba 1000/1000, 99/100, 0 poza filtrami, p95 9,726 i 232,874 ms. Niespełniony czas dla parafraz. Zachowujemy wynik przygotowania kandydatów dla ostatniego filtra w obrębie niezmiennej biblioteki.
API 37, semantic-fusion.sh, granite/run.5SCeXU7I. Ten sam zbiór po zmianie. Dokładne tytuły i aliasy 1000/1000, Recall@10 99/100, 0 poza filtrami, p95 odpowiednio 9,019 ms i 25,054 ms. Kontrole braku i uszkodzenia modelu zachowały wyszukiwanie tekstowe. Granite ONNX pracował na urządzeniu. Zbiór syntetyczny, 30 tys. ID, w tym powtarzalne teksty tła i wykluczone kopie docelowych opisów. Wynik nie mierzy jakości na prywatnej bibliotece ani dla polskich parafraz.
fusion21-final — Debug i Release po 221/221, Rust 5+17, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (8/16 ostrzeżeń), APK Release 130698737 B, CRC PASS. Codex 35%.

## 22 · Trwała kolejka okładek

Start 35%, odczyt przed implementacją 36%. Test w izolowanym lab. Używamy WorkManager i Coil z kontrolowanym sygnałem dostępności oraz lokalną odpowiedzią PNG. Zaplanowane dwie pauzy, dwie utraty łączności i zakończenie procesu podczas aktywnego zadania. Zmiana listy zastępuje niezapisany element. Liczymy żądania według ID, a po przerwaniu sprawdzamy ponownie zawartość dysku.
API 37, cover-worker.BOXhEr9V 2/2. Pauzy po 71 i 231 obrazach, kontrolowana utrata dostępności po 151 i 311, zmiana procesu przy 401. Po zmianie PID ten sam identyfikator pracy osiągnął SUCCEEDED z licznikami 500/500. Numer 499 zastąpiony numerem 500. Każdy z 500 plików obecny na dysku, po jednym wywołaniu, 0 nowych podczas blokad. Regresja cover-prefetch.sQxIU7Q4 2/2, 500 z dysku bez sieci. Test z prawdziwym WorkManagerem, kontrolowanym transportem i stanem Wi-Fi, bez restartu całego Androida.
worker22-final — Debug i Release po 221/221, Rust 5+17, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (8/16 ostrzeżeń), APK Release 130698737 B, CRC PASS. Codex 36%.

## 23 · Dostępność Media3

Start 36%. Testujemy 20 przełączeń pomiędzy dwiema ścieżkami PL, po 10 na format. W HLS wymagamy oznaczenia audiodeskrypcji. Gdy ekstraktor nie przekazuje roli, wyświetlamy numer i odtwarzamy wybór tylko dla zgodnego źródła. Sprawdzamy fokus przy skali 200% w dwóch orientacjach i odczyt preferencji po zmianie PID.
Pierwszy obieg zatrzymał się na Tab do przycisku odtwarzania. Lint zakwestionował przechwytywanie zdarzeń w ComponentActivity (RestrictedApi), więc obsługa klawiszy należy do widoku paska. W regresji po przywróceniu napisów oba języki były zgodne, ale po przewinięciu liczba aktywnych cue wynosiła zero. Ponowny wybór ścieżki nie wystarczył. Zmiana na pełną oś czasu dla źródeł z zewnętrznymi napisami dała 20/20 obrotów. Użyte dwie metody Media3 1.8 mają oznaczenie deprecated. Wrócić do tego przy aktualizacji odtwarzacza.
API 37, player-accessibility.tjJk3uzF. 20/20 przełączeń audio PL, Tab i Shift+Tab między 8 kontrolkami w pionie i poziomie przy 200% czcionki, sprawdzona widoczność przy przejściu do przodu. HLS rozpoznaje audiodeskrypcję, MP4 w Media3 1.8 nie przekazał roli i używa numerów. Po zmianie PID zachowane HLS AD, rozmiar 150%, wysoki kontrast i tekst PL. Testowe tony, bez oceny słuchowej. player-tracks.jgQAOL5q 2/2 (20 obrotów, maksymalna różnica 0 ms), player-recovery.M3NvSqt2 5/5 + 3/3. Limit zewnętrznych napisów 4 MiB, także dla odpowiedzi bez długości. AVD wyłączony. Kolejka 24–26 zaczyna się od migracji dekodera.
access23-verified — Debug i Release po 222/222, Rust 5+17 (osobny benchmark pominięty), verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (8/16 ostrzeżeń), APK Release bez podpisu 130698737 B, CRC PASS. Codex 36% (start 35%). PYTANIA_DO_HAU: brak.

## 24 · Media3 i współczesny WebVTT

Start 38%. Zachowuję compileSdk 35 i wybieram Media3 1.9.4. Sprawdzone metadane AAR media3-common 1.10.1 i 1.11.1 wymagają SDK 36. Przed zmianą przewijanie aktywnego napisu wymagało dwóch przestarzałych przełączników. Próg 100/100 na 30 różnych cue, 50 prób dla każdego kontenera, z utrzymaniem kontroli hostów i 4 MiB.
API 37. Pierwsza próba 22/100, ostatni napis znikał po skoku na 29,5 s. Jawna granica ostatniej kwestii w SidecarParsers rozwiązała problem bez przestarzałych API. caption-seek.SPXPbRIQ 100/100, 0 obcych otwarć. player-accessibility.QafXZ7LN 20/20 przełączeń, fokus 8/8 w obu orientacjach przy 200%, przywrócenie po zmianie PID. player-tracks.qqnLjUTk 20/20 (maks. 18 ms), player-recovery.WWjpvfFN 5/5 + 3/3.
media24-final — Debug i Release po 222/222, Rust 5+17, verify 2×9/9 i kontrolowany exit 1, lint 0 błędów (16/16 ostrzeżeń, w tym 8 GradleDependency w Debug), APK Release 130731605 B, CRC PASS. Codex 39%.

## 25 · Wyszukiwanie wielojęzyczne

Start 39%. Z góry ustalone 100 nowych par opis–parafraza na język PL, EN i JA, pełny wspólny indeks Granite 30 000 różnych syntetycznych opisów, 1000 dokładnych aliasów łącznie i wykluczenie rekordów przez filtr. Próg osobno ≥90/100 i p95 ≤200 ms od zapytania do gotowej listy po rozgrzaniu bez czasu indeksowania. Bez dostrajania na zbiorze pomiarowym. Brak automatycznego tłumaczenia.

AVD API 37, 30 tys. wpisów. Granite 97M z tytułem uzyskał PL/EN/JA 32/84/97, z samym opisem 43/86/100. Na 300 parach bez tła wynik PL na hoście 72/100. Zmieniłem metodę na opcjonalny lokalny multilingual-E5-small INT8 z kontrolą obu skrótów, oddzielnymi prefiksami i średnią tokenów. Granite i FTS pozostają dostępne. Weryfikacja jakości dotyczy E5. Testy na tym samym zbiorze służyły wyborowi modelu, do niezależnego pomiaru potrzeba nowych par.
AVD run.1rCVDp53 — indeks 75,874 s, Recall@10 PL 94/100, EN 95/100, JA 100/100. Odpowiednio p95 20,74 / 19,62 / 19,12 ms. Aliasy 1000/1000, p95 8,46 ms, poza filtrami 0. Zapis i wznowienie indeksu po zmianie procesu PASS, zmiana wersji unieważnia stary indeks. Syntetyczne tło powtarza szablon. Nie mierzyliśmy jakości tagów E5.
lang25-final — Android Debug i Release po 225/225, Rust 5+18 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 16 ostrzeżeń, APK Release 130739285 B. Limit 39%.

## 26 · Podróż offline

Start 40%. Ustawienia łączą budżet okładek wybranej listy z indeksowaniem całej biblioteki i kolejką wysyłki po odzyskaniu sieci. Osobne sprawdzenie odczytuje stan dysku, testuje FTS i porównuje zawartość indeksu z aktualnymi wpisami. To kontrola chwilowa, system może usunąć dane cache. Pozycje 27–29 zapisane w QUEUE.md.

Izolowany AVD z Androidem 17. BOOT_COUNT wzrósł z 2 do 3. Logi w android/.verification/trip.fhPfgZo3 i android/.verification/trip.lnY8p2R9. Z limitem 16 MiB zapisano 500 testowych grafik 8×8 o łącznym rozmiarze cache 81 000 B. Odczyt DISK 500/500, 0 dodatkowych żądań okładek, zgodność 500 wektorów E5, FTS 100/100. Po 100 edycjach i 3 synchronizacjach AVS1 wysłano 1 paczkę. Na obu końcach 500 unikalnych wpisów i 100 poprawionych postępów, kolejka pusta. Transport syntetyczny, brak testu produkcyjnego Huba, systemowej utraty sieci i kliknięć w Compose. AVD wyłączony i nieobecny na liście ADB.
trip26-final — Android Debug i Release 225/225 każdy, Rust 5+18 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 16 ostrzeżeń, APK Release 130739285 B. Limit 40% (start etapu 40%).

## 27–29 · Odbiór lokalny
01:50 · start etapów i przygotowania niezależnych testów 41%.
01:50 · 41.0% — przygotowanie odtwarzacza.
01:50 · 41.0% — przygotowanie konfliktów synchronizacji.

Etap 27. Zamrożony CrossCorpus.kt 0b5941fad6c9628f6ed600b1ec0b8415c5b011fba9758de99115de2692900709. 30 scen × 10 bohaterów, w każdym kierunku inne sceny, 29 700 nowych kombinacji tła. Tagi na 100 angielskich opisach (10 tematów w 10 kontekstach). Granite jako baza, E5 jako kandydat. Progi dotyczą kandydata, pomiar po rozgrzaniu.

Porównanie po 100 zapytań PL→EN / EN→JA / JA→PL. Granite cross.TcZrHnGh osiągnął 74/99/46 trafień i p95 25,63/26,39/24,42 ms. E5 cross.Ap9OS8FP osiągnął 54/70/41 i p95 21,30/24,30/20,87 ms. Oba macro-F1 1,00 i zero zapisów. E5 nie spełnia progu wyszukiwania między językami. Zmieniłem metodę na symetryczne osadzanie parafraz MiniLM bez prefiksów. Korpus i progi pozostały zamrożone. Dostępny tylko lokalny import z kontrolą SHA-256 modelu i tokenizera. Wyniki służą wyborowi modelu na syntetycznych tekstach, bez wniosków o prywatnej bibliotece.
MiniLM cross.YtK2Xqhe na AVD. Recall@10 100/100, 100/100 i 92/100. p95 22,27/25,97/22,02 ms. Tagi macro-F1 0,94136, 90 trafień i 0 błędnych propozycji, 10 pominiętych, 0 zmian w pliku biblioteki. Polecamy MiniLM do wyszukiwania między językami. Modele poza APK.
cross27 — Android Debug i Release 225/225 każdy, Rust 5+18 (1 pominięty benchmark), verify 2×9/9 i próba negatywna PASS, lint 0 błędów i po 16 ostrzeżeń, Release 130739285 B. Limit 42% (start 41%).

## 28 · Wznowienie pobierania na podróż

Start 42%. Plan Rust/JNI rozróżnia budżet cache i rezerwę na zapis biblioteki (8 MiB + 128 KiB na miniaturę). Kontrola dysku przed każdym wznowieniem i przypięcie DNS oraz gniazd do Wi-Fi. AVD rozruchy 3/4/5, logi trip28.1.9aBTzKpU, trip28.2.UuX3gB6e, trip28.3.PI7aof29. Przy 16/32/64 MiB zapisano 171/343/500 miniatur (16 678 143 / 33 453 819 / 48 766 500 B). Po 10 kontrolowanych utratach Wi-Fi i braku miejsca w każdej fazie 0 powtórek, 0 żądań komórkowych, zachowano 100 edycji, 500/500 odczytów DISK. Typ sieci i wolne miejsce symulowane, bez fizycznego modemu. Powtórne testy cover-prefetch.7IeSnD49 i cover-worker.uzB6V0Zu PASS. AVD wyłączony.
trip28-final — Android Debug i Release po 228/228, Rust 5+19 (1 pominięty benchmark), verify 2×9/9 i próba negatywna PASS, lint 0 błędów i po 16 ostrzeżeń, Release 130755957 B. Po próbie AVD zmieniono domyślny odczyt wolnego miejsca na StatFs.availableBytes, aby nie liczyć odzyskiwalnego cache. Testy z wymuszonym brakiem miejsca wstrzykują odczyt. Limit 42% (start 42%).

## 29 · Powrót do odtwarzania i uzgadnianie zmian

Start 42%. Odtwarzacz zapisuje lokalnie do 64 pozycji dla skrótów pełnego URL, z językiem audio, rolą i napisami. Wymiana między instalacjami obejmuje postęp odcinków i oceny, bez przesyłania pozycji czasowej ani adresu. Zmiana podpisanego URL może utworzyć osobną pozycję.
AVD AnimeVault_API37, playback-handoff.F6JdwP9g — 20/20 po zmianie PID, MP4 i HLS po 10, maksymalne odchylenie 518 ms, audio i napisy zgodne, 0 otwarć obcych hostów i 0 adresów testowych w telemetrii lub preferencjach. Kontrolowane zamknięcie aktywności, bez nagłej utraty zasilania.
trip-conflicts.8KdQ8THY — dwie instalacje lab z różnymi UID na jednym AVD, testowy Hub, uwierzytelnione koperty AVS1. 100 równoczesnych zmian, po 50 z większym postępem po każdej stronie. Zachowano większe postępy i niezależne oceny. Po 3 synchronizacjach na każdą instalację 2 wysyłki, 0 utrat, duplikatów i wycieków w sprawdzonych polach.
Regresje AVD — player-tracks.B9616JMh, player-recovery.uFEfTtHz 5+3, player-accessibility.wLj02jj1 20 przełączeń przy 200%, caption-seek.pQWhBvFx 100/100. AVD wyłączony. Dalsza kolejka 30–32 obejmuje długie opisy, priorytety pamięci podróży oraz opcjonalne przenoszenie pozycji odtwarzania.
handoff29 — Android Debug i Release po 228/228, Rust 5+19 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 16 ostrzeżeń, Release 130755957 B. Limit 43% (start etapu 42%). PYTANIA_DO_HAU: brak.
02:20 · 43.0% — start 30–32 i przygotowanie priorytetów.
02:20 · 43.0% — przygotowanie zgody i szyfrowania.

## 30 · Długie opisy

Start 43%. Korpus zamrożony przed próbą. 300 nowych par w trzech językach, 10 bohaterów × 10 scen na język, 29 700 opisów tła. Dwa pola językowe, treść docelowa po ponad 96 tokenach. Liczymy trafienia wpisu w pierwszej dziesiątce, czas rozgrzanej ścieżki bez renderowania. MiniLM, 1000 aliasów i filtr statusów. Indeks v4 zachowuje szyfrowanie i separację od danych użytkownika.
AVD API 37 long.Bdtqci3R. Indeks 30 tys. wpisów w 99,785 s, Recall@10 PL/EN/JA 100/100 każdy, p95 116,96/110,36/111,30 ms. Aliasy 1000/1000 p95 92,83 ms, 0 naruszeń filtrów i duplikatów. Po otwarciu ponownym zgodność 300/300, zmieniony koniec odrzucony. Korpus syntetyczny ze wspólnym wstępem, bez oceny na prywatnych danych.
long30 — Debug i Release po 229/229, Rust 5+20 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 16 ostrzeżeń, Release 130770245 B. Limit 44% (start 43%).

## 31 · Priorytety podróży

API 37, trzy logi trip31 w katalogu weryfikacji, liczniki uruchomień 6/7/8. Rust wybiera kolejność i pliki do usunięcia. Warstwa Coil odrzuca przeterminowane zapisy i nadmiarowe dane przed zatwierdzeniem. Pierwsza próba ujawniła problem przy zwrocie null przez edytor. Po zmianie na IOException pełne trzy fazy PASS. Trzy listy, 300 chronionych, 0 utraconych, 5 zmian limitu, 100 edycji, 1000/1000 trafień offline, odmowa z ostrzeżeniem przy niewystarczającym miejscu. Regresje cover-prefetch oraz cover-worker po 500 miniatur PASS. Zamknięto AVD.
trip31-final — Android Debug i Release po 232/232, Rust 5+22 (1 pominięty benchmark), verify 2×9/9 i próba negatywna PASS, lint 0 błędów i po 17 ostrzeżeń, Release 130853557 B. Limit 44%.

## 32 · Przenoszenie pozycji za zgodą

Domyślnie wyłączone, zgoda osobno na obu urządzeniach. Zaszyfrowany rekord AVPOS02 bez URL, słownik Rust ograniczony do UUID v4 materiału, licznika i pozycji. AES-256-GCM z niezależnym kluczem Keystore dla zapisów lokalnych oraz kluczem wyprowadzanym z hasła dla wymiany. Rozstrzyga wyższa rewizja, potem dalsza pozycja. W trakcie testów poprawiono moment odczytu po pauzie.
AVD API 37, dwa różne UID na jednym emulatorze, skrypt cross-device-resume, odtwarzanie Media3 po zmianie adresu i ponownym uruchomieniu procesu. 40/40 wznowień (20 MP4 i 20 HLS), do 697 ms, 100/100 konfliktów, 8 powtórzeń i 10 prób negatywnych. Zero transferów bez zgody oraz trafień znaczników URL i danych testowych w kontrolowanych kopertach i telemetrii. Pliki testowe przekazano między instalacjami lokalnie. Obsługa selektora przez użytkownika i dwa fizyczne telefony poza próbą.
resume32-final — Android Debug i Release po 235/235, Rust 5+24 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 19 ostrzeżeń, Release 130885301 B. Regresje playback-handoff 20/20 do 593 ms, trip-conflicts 100/100 po 3 rundach, 0 strat i duplikatów. AVD wyłączony. Kolejka 33–35. Limit 45% (start 43%). PYTANIA_DO_HAU: brak.

## 33–35 · Start z 40f4c83, limit 46% przed przygotowaniem etapu 33.
2026-12-21 03:20 · Etap 34 · limit 46%.
2026-12-21 03:20 · Etap 35 · limit 46%.

### 33 · Odbudowa indeksu

Próg przed próbą wynosi Recall@10 ≥90/100 i p95 ≤200 ms dla każdego z PL, EN i JA. Osobno wymagane 1000 dokładnych aliasów, 5 przerwań procesu i brak nieaktualnych wyników. Zmiana wyszukiwania lub filtrów odcina poprzedni stan Compose przed startem nowego obliczenia. API 37 SearchGenerationTest PASS (3 generacje). Baza HybridSearchTest 30 tys. wpisów, 1000/1000 exactTop1, 0 poza filtrami, hybrydowe p95 6,43 ms. Ta baza mierzy wyłącznie warstwę tekstową.
Próba index-recovery na API 37 i MiniLM. Po 128, 256, 384, 512 i 640 zapisanych zmianach nastąpiło zakończenie procesu. Każdy nowy PID odzyskał właściwą partię. Pozostałe 360 zmian zapisano bez powtórzeń, po ponownym otwarciu 0 dodatkowych zapisów i 0 starych trafień. Podczas odbudowy 5×200/200 aliasów. Na 30 tys. wpisów Recall@10 PL, EN, JA po 100/100, p95 odpowiednio 110,59 / 101,21 / 105,17 ms. Dane syntetyczne. AVD wyłączony.
index33 — Debug i Release po 236/236, Rust 5+25 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 19 ostrzeżeń, Release 130967701 B. Limit 47%.

## 34 · Naprawa pakietu podróżnego

API 37, trip-repair, BOOT_COUNT 8 → 9 → 10. Wykryto 100 braków i 50 uszkodzeń (błędne bajty i ucięte obrazy). Naprawiono kolejno 60/120/150, najpierw 60 chronionych. W 10 symulowanych zmianach sieci 0 żądań komórkowych, 0 powtórzeń i 0 zmian postępu. Po 2 restartach 1000/1000 odczytów z dysku bez pamięci podręcznej RAM. Dla API 26–27 skuteczność odrzucania częściowych obrazów przez BitmapFactory niezmierzona.
trip34-final — Debug i Release po 237/237, Rust 5+25 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 19 ostrzeżeń, Release 130967701 B. DEX zawiera nowe liczniki. Regresje cover-prefetch i cover-worker po 500 miniatur PASS. AVD wyłączony. Limit 47%.

## 35 · Zarządzanie zapisanymi pozycjami

AVD API 37, dwa UID, faktyczny selektor dokumentów Androida. Import i usunięcie wymagają jednorazowego zatwierdzenia przy niezmienionym stanie lokalnym. Zgoda domyślnie wyłączona. Klucze lokalne Keystore oraz plik AVPOS02 pozostają chronione AES-256-GCM.
Próba resume-documents dała 20/20 wznowień (10 MP4, 10 HLS) po zmianie adresu, maksymalnie 560 ms. Dziesięć anulowań, 10 cofnięć zgody, 10 odrzuceń i 0 zapisów po odmowie. Usunięto tylko wskazany punkt kontrolny, pozostałe zaszyfrowane rekordy zgodne po restarcie. Trzy porównania magazynu po zmianie procesu PASS. Zero trafień wzorców URL, URI, identyfikatorów i znaczników testowych w sprawdzonych JSONL. Systemowy selektor obsłużony przez agent-device, decyzje na podglądzie sprawdzone programowo. Bez dwóch fizycznych telefonów. AVD wyłączony, syntetyczne rekordy testowe posprzątane, zachowane 20 zaszyfrowanych plików w Downloads/AV35Lab01 na AVD.
Kolejka 36–38 obejmuje ranking kandydatów, integralność miniatur i dostępność przenoszenia ustawień. PYTANIA_DO_HAU: brak.
resume35-final — Android Debug i Release po 241/241, Rust 5+25 (1 pominięty benchmark), verify 2×9/9 i kontrola negatywna PASS, lint 0 błędów i po 19 ostrzeżeń, Release 130967701 B. SHA-256 unsigned 9b1647f39421deefe454258c0c3f8613fff7ac8f9dcda3ac87099bc755aeed24. Limit 48% (start 46%).

## Etapy 36–38 · baza a22a26b
2026-12-21 04:20 · Etap 36 · limit 49%.
2026-12-21 04:20 · Etap 37 · limit 49%.
2026-12-21 04:20 · Etap 38 · limit 49%.

### 36 · Warunki porównania przed pomiarem

Punkt odniesienia to pełne punktowanie najlepszych fragmentów w Rust. Dla tej samej biblioteki 30 tys. wpisów, 300 zapytań PL/EN/JA oraz tych samych filtrów porównujemy rozgrzane rankingi na jednym AVD API 37. Recall@10 oznacza udział trafień z dokładnej dziesiątki, nie trafienie jednego oczekiwanego tytułu. Próg 0,99 oraz p95 kandydata ≤80% p95 bazy, 1000/1000 dokładnych aliasów i zero wyników spoza filtrów. Jeżeli choć jeden warunek zawiedzie, pozostaje dokładny ranking. Nie zmieniamy modelu, progu ani korpusu w trakcie próby.
API 37, MiniLM, 12 rozgrzewek i 300 par w naprzemiennej kolejności, 29 tys. dozwolonych z 30 tys. wpisów. Dokładny Rust → indeks kandydatów p95 6,021 → 10,494 ms. Z JNI 7,083 → 11,532 ms. Wynik dotyczy punktowania gotowego wektora, bez kodowania ONNX i UI. Współdzielenie obliczeń identycznych wektorów nie zrównoważyło kosztu indeksu na tym korpusie. Recall@10 po 1000/1000 PL, EN, JA, 1000/1000 aliasów, 0 obejść filtrów. Decyzja KEEP_EXACT, kod 3, USE_CANDIDATES pozostaje false. Dowód w android/.verification/granite/candidates.ZHvyFBTt/receipt.json. AVD wyłączony.
candidates36 — Debug i Release po 242/242, Rust 27 + 2 + 3 PASS (1 pominięty benchmark), verify 2×9/9, lint 0 błędów i 19 ostrzeżeń na wariant, APK 130994453 B.

### 37 · Integralność miniatur

API 26 i 37, po 1000 migracji, 80 utraconych rekordów metadanych, 100 ucięć i 50 podmian po migracji. Na każdym AVD 150/150 wykryć i napraw, 3 symulowane przerwy z braku miejsca, 1000/1000 odczytów offline. Zero dodatkowych pobrań zdrowych obrazów, zmian biblioteki i naruszeń budżetu przy 2335 kontrolach. Szczyt 11002248 i 11015248 B z 16777216 B. Dowody w android/.verification/trip37.26.vxZFZu95 i trip37.37.PxvRC8nX. Pierwsze ustalenie sumy dla starego obrazu wymaga zaufania poprawnie zdekodowanym danym.
integrity37 — Debug i Release po 243/243, Rust 28 + 2 + 3 PASS (1 pominięty benchmark), verify 2×9/9, lint 0 błędów i 19 ostrzeżeń na wariant, APK 131028357 B. Trip-repair API 37 po dwóch restartach i 10 zmianach sieci 150/150, 0 powtórek, 1000 trafień offline. Oba AVD wyłączone.

### 38 · Transfer ustawień Media3

Zgoda domyślnie wyłączona, trzy niezależne opcje audio, napisy i audiodeskrypcja. Rust sprawdza wszystkie 8 masek. AVPOS02 bez opcji, AVPOS03 z opcjami, AES-256-GCM. Android API 37, dwa odrębne UID na jednym AVD, syntetyczne MP4 i HLS w obu kierunkach z ponownym otwarciem procesu. Dowód android/.verification/resume-accessibility.Nds6VC8x — 40/40 wznowień (20 MP4 i 20 HLS), 20/20 AVPOS02, 10/10 jawnych zamienników, maksymalne odchylenie 542 ms. Odmowa i anulowanie bez zapisów. Kontrola JSONL w 6 fazach bez wykrytych adresów, identyfikatorów i danych testowych. Przenoszono zaszyfrowane rekordy, poza zakresem fizyczne telefony i ręczny wybór dokumentu. AVD wyłączony.
Etapy 36–38 zamknięte lokalnie. Dodano 39–41, następny pomiar dotyczy wyszukiwania podczas wpisywania. Codex 49% → 51%. PYTANIA_DO_HAU: brak.
access38 — Debug i Release po 244/244, Rust 29 + 2 + 3 PASS (1 pominięty benchmark), verify 2×9/9, lint 0 błędów i 19 ostrzeżeń na wariant, APK 131054885 B.

2026-12-21 04:49 · Etap 39 · limit 51.0%

2026-12-21 04:50 · Etap 40 · limit 51.0%

2026-12-21 04:50 · Etap 41 · limit 51.0%

### 39 · Kryteria przed pomiarem
API 37, 30 tys. syntetycznych wpisów i 300 sekwencji PL/EN/JA. Mierzymy od ostatniej zmiany zapytania do publikacji tekstowych wyników po rozgrzaniu, łącznie z opóźnieniem wpisywania. Wymagamy p95 ≤250 ms, zgodności wszystkich końcowych dziesiątek z wyszukiwaniem synchronicznym oraz 0 publikacji z nieaktualnego żądania. Pozostaje dokładny ranking z etapu 36. Odbiór android_jvm wymaga obu testów prywatności także przy pominięciu lub usunięciu testu.

Przed integracją, zainstalowana para lab API 37, hybrid-search.w5SO5GZp. 1000/1000 dokładnych wyników na pierwszym miejscu, 0 poza filtrami, p95 6,935 ms z FTS, 6,949 ms bez. Sam silnik bez wpisywania i bez interfejsu.
Wynik końcowy API 37 po rozróżnieniu anulowania w telemetrii. search-typing.eNn3Era3, 12 rozgrzewek, p95 185,274 ms (z opóźnieniem 120 ms), 300/300 zgodnych dziesiątek po 100 na język, 100 zmian generacji i 100 filtrów, 0 spóźnionych podmian. Pomiar publikacji w Compose bez klawiatury i renderowania GPU. Dodatkowo hybrid-search.VErUn5vV, 1000/1000 pierwszych miejsc, p95 FTS 7,707 ms i 0 obejść filtrów. Utrzymano ranking dokładny. API 37 wyłączony. CANCELLED nie zalicza wyszukiwania w Rust. Weryfikator potwierdza testy prywatności dla sukcesu i błędu, także po rotacji.
typing39 — Debug i Release po 249/249, Rust 29+2+3 oraz osobny benchmark Release 1/1, verify negatywny exit 1 i dwa 9/9, lint 0 błędów i 19 ostrzeżeń na wariant, APK 131054885 B. Limit 52%.

### 40 · Wykaz sum i odbudowa pakietu
API 26 i 37. Po utracie 1000 metadanych Coil i zmianie procesu wykryto 50/50 podmian. Po naprawie 20 kolejny proces naprawił pozostałe 30. Odczyty offline 1000/1000, pobrania zdrowych obrazów, zmiany biblioteki i naruszenia limitu 0. Szczyt logicznych bajtów 11066248 B i 11079248 B przy limicie 16777216 B, razem z wykazem. Po utracie obu źródeł 1000/1000 obrazów bez znanej sumy, zero potwierdzonych. Dowody android/.verification/trip40.26.PCEWNq0R i trip40.37.5yeZu6wU. Regresja trip-integrity na obu API po 150/150 napraw i trzy przerwy z braku miejsca. Oba AVD wyłączone. Limit przy integracji 53%.
manifest40 — Debug i Release po 252/252, Rust 30+2+3 oraz osobny benchmark Release 1/1, verify negatywny exit 1 i dwa 9/9, lint 0 błędów i 19 ostrzeżeń na wariant, APK 131055093 B.

### 41 · Zbiorczy transfer przez systemowy selektor
API 37, dwa UID lab na jednym emulatorze. BATCH_SAF=1, dokument AVBAT01 zabezpieczony AES-256-GCM. Dowód android/.verification/resume-batch.tnYN1uyc. Zapis, anulowanie i otwarcie przez DocumentsUI. Po wyborze pliku narzędzie zgłosiło powrót do launchera, ale test zakończył odczyt i zweryfikował dane po restarcie obu procesów. Bez ponawiania wyboru. 100/100 zgodnych punktów, 30 konfliktów (15 lokalnych, 15 przyjętych), 70 nowych i 0 utraconych zmian. Zero zapisów przy odmowie, uszkodzeniu dokumentu, błędzie odczytu, zmianie po podglądzie i przerwaniu przed zapisem. Sprawdzone 21 generacji JSONL, bez PII/URL lub utraconych zdarzeń. Wybory w podglądzie były sterowane przez test na produkcyjnej logice. Nie badano ergonomii dialogu ani fizycznych telefonów. AVD wyłączony.
Etapy 39–41 kończą się lokalnie, bez publikacji. Kontrole Gitleaks plików i historii etapów 39 i 40 po 0/0 (scan.TidoKt, scan.oR8e21). Następne 42–44 w QUEUE.md. Limit 51% → 53%. PYTANIA_DO_HAU: brak.
batch41 — Debug i Release po 257/257, Rust 32+2+3 oraz osobny benchmark Release 1/1, verify negatywny exit 1 i dwa 9/9, lint 0 błędów i 20 ostrzeżeń na wariant, APK 131080117 B. Pozostawiono sugestię UseKtx w ResumeTransfer, ponieważ wycofanie zmian wymaga wyniku logicznego commit().

2026-12-21 05:20 · Etap 42 · limit 53.0%

2026-12-21 05:20 · Etap 43 · limit 53.0%

2026-12-21 05:20 · Etap 44 · limit 53.0%

### 42 · Pomiar zimnego indeksu
Zamrożone kryteria. Czas od pierwszego zapytania przy otwartej bibliotece 30 tys. wpisów do pierwszych trafień tekstowych z nową instancją indeksu, bez wcześniejszego przeszukania tej instancji. Próg p95 ≤500 ms dla 30 startów. Końcowy ranking 300/300 dziesiątek PL/EN/JA, bez podmian przez starsze żądanie. To pomiar indeksu, osobno od startu procesu Androida. Odbiór prywatności obejmuje również zachowane generacje JSONL aplikacji lab, walidowane w pamięci na hoście bez zapisywania wierszy.

API 37 PASS. search-cold-hybrid.s6CtVX4b, 30 zimnych indeksów z trafieniami, p95 podglądu 21,777 ms. Pełny FTS p95 748,823 ms dla 300 zapytań i 1017,081 ms dla pierwszych 30 zapytań po jednym na indeks. Top 10 zgodne 300/300, 0 podmian. Przerwanie transakcji FTS i odbudowa PASS. Rozgrzany indeks 300/300 p95 185,651 ms. Osobna próba Granite 99/100 semantycznych, 1000/1000 dokładnych, 0 poza filtrami. Walidator JSONL potwierdził 3437 rekordów bez pól prywatnych.
Etap 42 PASS. Debug i Release po 260/260, lint 0 błędów i 20 ostrzeżeń na wariant, Rust 32+5+1, benchmark Release p95 2,611 ms Recall 1,0, verify 2×9/9 i próba negatywna PASS, APK 131080117 B, Gitleaks drzewo i historia 0/0. Limit 55% (start 53%).

### 43 · Odzyskiwanie zaufania do miniatur
Test trip-revalidate.sh na Androidzie 26 i 37. Z 1000 miniatur 200 bez sum, wybrano 120. Na każdym API 120 pobranych i potwierdzonych, 80 nadal bez sumy, 1000/1000 trafień offline po dwóch zmianach sieci i anulowaniu. 0 zdrowych pobrań, 0 komórkowych, 0 naruszeń budżetu, maksymalnie 11079248 B z 16777216 B. Dysk Coil rzeczywisty, transport i stany sieci symulowane. Trzy awarie bez utraty poprzednich plików. Regresje manifestu 50/50 i integralności 150/150 na obu API. JSONL 2×11 prawidłowych rekordów, uprawnienia 700/600.
Etap 43 PASS. Android Debug i Release po 263/263, lint 0 błędów i 20 ostrzeżeń na wariant, Rust 32+5+1, benchmark Release p95 2,474 ms Recall 1,0, verify 2×9/9 i kontrola negatywna PASS, APK 131097557 B, Gitleaks drzewo i historia 0/0. Limit 55%.

### 44 · Przegląd importu po zmianie konfiguracji
API 37, resume-review-lifecycle.sh PASS także przy trzech akcjach w tej samej klatce. Wybory istnieją tylko w ViewModel. 100 pozycji, 30 konfliktów, 10 obrotów, cztery różne PID. Po każdym z trzech restartów zgoda i ponowne otwarcie dokumentu. 0 przedwczesnych zapisów, 85 przyjętych i 15 zachowanych. Kontrola Bundle i 12 generacji JSONL testu oraz 1 aplikacji bez haseł, pozycji, PII i URL. Kontrolowany wybór dokumentu, rzeczywisty FileProvider i Android Keystore. Format AES-256-GCM bez zmian. Testy na syntetycznej bibliotece lab. Oba AVD wyłączone. Kolejne etapy 45–47 w QUEUE.md.
Etap 44 PASS. Debug i Release po 265/265, lint 0 błędów i 20 ostrzeżeń na wariant po korekcie progu Content Capture. Rust 32+5+1, benchmark Release p95 2,619 ms Recall 1,0, verify 2×9/9 i kontrola negatywna PASS, APK 131113941 B. Gitleaks drzewo i historia 0/0. Limit 55% (start 53%).
