# Publikacja AnimeVault na GitHubie

Ten folder jest osobną, oczyszczoną kopią projektu. Nie zawiera lokalnej bazy anime, kopii zapasowych, danych Keychain, `DerivedData`, ustawień użytkownika Xcode ani danych podpisu. Po pierwszym uruchomieniu aplikacja tworzy na komputerze użytkownika nową, pustą bazę.

## 1. Ustaw prywatność konta GitHub

Jeżeli nie chcesz ujawniać prywatnego adresu e-mail w commitach, w GitHub wejdź w **Settings → Emails**, włącz ukrywanie adresu i skopiuj swój adres `noreply`. Następnie ustaw go tylko dla tego repozytorium:

```sh
git config user.name "Nazwa widoczna na GitHubie"
git config user.email "TWÓJ_ADRES_NOREPLY_Z_GITHUBA"
```

Nazwa konta GitHub i nazwa autora commita pozostaną publiczne. Użyj pseudonimu, jeśli również ich nie chcesz ujawniać.

## 2. Utwórz puste repozytorium

Na GitHubie wybierz **New repository**, podaj nazwę, np. `AnimeVault`, i wybierz **Public**. Nie dodawaj automatycznie README, `.gitignore` ani licencji, ponieważ te pliki są już lokalnie.

Jeśli chcesz udostępnić kod na licencji open source, dodaj wybraną licencję przed publikacją. Bez pliku `LICENSE` inni mogą oglądać kod, ale domyślnie nie otrzymują szerokiego prawa do jego kopiowania i modyfikowania.

## 3. Sprawdź zawartość przed pierwszym commitem

W Terminalu przejdź do tego folderu i wykonaj:

```sh
git init -b main
git add .
git status --short
git diff --cached --name-only | grep -E '(Backups|DerivedData|xcuserdata|\.sqlite|\.env|\.p12|\.pem|\.key|\.dSYM)'
```

Ostatnie polecenie nie powinno niczego wyświetlić. Jeśli pokaże plik, nie wykonuj commita, dopóki go nie usuniesz z indeksu i nie dodasz do `.gitignore`.

Następnie utwórz commit:

```sh
git commit -m "Initial public release"
```

## 4. Wyślij kod na GitHub

Skopiuj adres HTTPS pustego repozytorium i wykonaj:

```sh
git remote add origin https://github.com/TWOJA_NAZWA/AnimeVault.git
git push -u origin main
```

GitHub może poprosić o zalogowanie przez przeglądarkę lub token. Nie wpisuj tokenu do plików projektu ani do README.

## 5. Publikacja gotowej aplikacji

Kod źródłowy i gotowa aplikacja to dwie różne rzeczy. Paczkę `.zip` dodaje się w repozytorium przez **Releases → Draft a new release**. Wybierz tag, np. `v1.0.0`, dołącz archiwum i opublikuj wydanie.

Nie publikuj buildów `Debug`, katalogu `DerivedData` ani `.dSYM`, ponieważ mogą zawierać lokalne ścieżki. Publiczną aplikację dla macOS najlepiej zbudować przez **Product → Archive**, podpisać certyfikatem **Developer ID Application** i notaryzować u Apple. Dołączona paczka `unsigned` nie zawiera bazy ani wykrytych danych osobowych, ale ma tylko podpis ad hoc — Gatekeeper może blokować ją na innych komputerach.

## 6. Sekrety i synchronizacja MAL

- Nie zapisuj Client ID, Client Secret ani tokenów w repozytorium.
- Dane logowania wprowadza się lokalnie; aplikacja przechowuje je w macOS Keychain.
- Każdy użytkownik powinien korzystać z własnej konfiguracji integracji MAL.
- Jeśli sekret kiedykolwiek trafi do commita, samo usunięcie pliku nie wystarczy: sekret należy natychmiast unieważnić i wygenerować nowy.
