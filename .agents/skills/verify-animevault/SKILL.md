---
name: verify-animevault
description: Odbiór lokalnej telemetrii Androida i biblioteki AnimeVault na izolowanych danych syntetycznych.
---

Uruchom z katalogu głównego repozytorium na hoście z JDK 21, Android SDK 35, Pythonem 3, Cargo i zależnościami offline.

```sh
python3 -B android/verification/verify.py
```

Wymagaj kodu 0, statusu PASS i dziewięciu zaliczonych kontroli w `android/.verification/verify-animevault.json`. Każdy przebieg używa nowego katalogu tymczasowego. Nie wskazuj biblioteki użytkownika, urządzenia ani Huba. Nie uruchamiaj równolegle z innym zadaniem Gradle tego checkoutu.

Sprawdź regresję poleceniem `python3 -B android/verification/test_verify.py`. Wywołuje verifier z `--force-failure`, wymaga FAIL i kodu 1 przy dodatkowym polu w JSONL. Następnie wykonaj dwa zwykłe przebiegi. Ostatni zastępuje lokalny raport. Przy błędzie podaj nazwę kontroli i kod, bez kopiowania surowych danych.

Zakres obejmuje repozytorium, zapis, ponowne otwarcie, wyszukiwanie, filtry i rozwiązywanie szczegółów na JVM oraz niezależną walidację Rust. Osobnego odbioru wymagają interfejs urządzenia, sieć i klient macOS. Zobacz [pokrycie](../../../docs/TELEMETRY-VERIFICATION-PATTERN.md).
