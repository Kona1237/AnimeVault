# Coil 2.7.0 i 3.7.0 · próba cache okładek

20.12.2026, baza 9a81ce3. Decyzja dla aplikacji jest zachowawcza. Pozostaje Coil 2.7.0. Android AAR coil-core-android 3.7.0 deklaruje minCompileSdk=37 i minCompileMinorSdk=1, a aplikacja ma compileSdk 35. Przed migracją sprawdzić również zgodność Kotlin 2.0.21 z metadanymi biblioteki i zależności Compose w oddzielnym buildzie.

Uruchom z katalogu repozytorium polecenie `android/verification/coil/run.sh` z JAVA_HOME wskazującym JDK 21 i ANDROID_HOME z platformą 35. Pierwsze uruchomienie pobiera brakujące pliki z Maven Central. Kolejne korzystają z lokalnych kopii. Skrypt wymaga zgodności SHA-256 przed użyciem i nie zmienia zależności APK.

Ten sam kod Java wywołuje DiskCache z obu Android AAR na macOS arm64, ze wspólnymi bibliotekami pomocniczymi i android.jar jako stubem. Każda z czterech rund używa świeżego katalogu na wersję, kolejność 2–3, 3–2, 3–2, 2–3. Limit 64 MiB jak w VaultCoverCache. Zapis 100 deterministycznych PNG 160×240, łącznie 11 557 900 B. Odczyt w przód i wstecz w procesie zapisującym, następnie w osobnej JVM bez zapisu okładek. Każdy odczyt musi być identyczny bajtowo. Brak klienta sieciowego. Dane tymczasowe są usuwane po próbie.

| Wersja | Po zapisie p50 / p95 | Po restarcie p50 / p95 | Trafienia |
|---|---|---|---|
| 2.7.0 | 56 / 77 µs | 97 / 192 µs | 1600/1600 |
| 3.7.0 | 65,5 / 105,5 µs | 106,5 / 204 µs | 1600/1600 |

W tabeli podano mediany ośmiu percentyli na fazę, każdy z 100 odczytów. W results.txt faza seed obejmuje odczyty po zapisie, reopen po restarcie. Mierzono otwarcie snapshotu, odczyt bajtów i zamknięcie. Generowanie i porównanie obrazów poza czasem. Systemowy cache plików pozostaje aktywny. Wynik nie dowodzi regresji na Androidzie. Brak pomiaru dekodowania, klatek Compose, polityki HTTP, przekierowań i zgodności starego cache przy aktualizacji. Kryterium +5% p95 klatki z radaru pozostaje otwarte.

Kontrola aplikacji na pierwotnych zależnościach w tym worktree. Test negatywny verifiera PASS (wymuszony exit 1), verify.sh 2 × 9/9. Gradle offline test :app:assembleDebug :app:lintDebug PASS. Debug i Release po 174/174 bez pominięć, z zewnętrznym checkoutem Rust Hub. Lint Debug 0 błędów, 5 ostrzeżeń i 2 informacje.
