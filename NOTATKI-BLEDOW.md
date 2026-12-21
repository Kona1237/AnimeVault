# Regresje Androida

Przy czcionce 200% domyślne przejście Tab między Compose i przewijanym paskiem nie zapewniało widoczności następnego przycisku. Pasek przekazuje fokus i przewija do wybranego elementu. Sprawdzaj Tab i Shift+Tab w pionie i poziomie.

W Media3 1.8 po przewinięciu wewnątrz aktywnego WebVTT pozostawały wybrane języki, ale lista aktywnych napisów była pusta. Ponowienie selekcji nie pomagało. Dla źródeł zewnętrznych sprawdzaj widoczny tekst także z wcześniej zapisaną preferencją napisów.

W Media3 1.9.4 przewinięcie na pauzie do środka ostatniego napisu pomijało go przy 29,5 s. Zewnętrzny WebVTT dostaje pustą próbkę w chwili końca. Przy każdej migracji sprawdzaj pierwszą, środkową i ostatnią kwestię po przewinięciach w obie strony.

Usuwanie wszystkich znaków łączących scalało japońskie sylaby z dakuten i bez niego. Normalizacja wyszukiwarki składa znaki po ujednoliceniu szerokości, a akcenty usuwa jedynie z pisma łacińskiego. Sprawdzaj parę ガラス i カラス oraz zapis półszeroki.

Quick Boot przywraca poprzednią sesję, dlatego test podróży wymaga wzrostu BOOT_COUNT. Odtworzenie tej samej rewizji testowego Huba z nową losową kopertą uruchamia ochronę AVS1 przed cofnięciem stanu. Między procesami zachowuj dokładne bajty już przyjętej koperty.

Zwrócenie null po odrzuceniu zapisu w Coil nie zatrzymało próby zgodnie z oczekiwaniem. Przy przekroczonym budżecie przerwij edycję i zgłoś IOException. Sprawdzaj liczbę wywołań transportu oraz stan chronionych plików.

Po pause() odczyt pozycji Media3 może wyprzedzić zatrzymanie wątku odtwarzania. W teście porównuj zapis z pozycją po obsłużeniu komunikatu na wątku odtwarzacza.

Zmiana wejścia produceState uruchamia nową pracę, ale poprzednia wartość może pozostać w kompozycji do startu producenta. Dla zapytań biblioteki twórz stan od nowa przez key i sprawdzaj wszystkie zatwierdzone klatki po podmianie danych.

API 26 zgłaszał PatternSyntaxException podczas inspekcji podróży. Zapis IsLatin w normalizacji zmieniono na sc=Latin. Sprawdzaj inicjalizację wyszukiwarki na minimalnym API i JVM.

Etap 39. Przy dołączeniu recomposera Compose ponownie zastosował ten sam stan oczekiwania. Sonda pomija wyłącznie powtórzenie tych samych wejść i tej samej referencji wyniku. Anulowanie zapytania opakowane w Result wyglądało jak sukces. Telemetria obsługuje anulowanie przed zwróceniem wyniku i nie wlicza go do pokrycia.

Etap 42. Syntetyczne tytuły z numerami wierszy dawały prawidłowe trafienia fragmentów w nieoczekiwanych grupach (1080 pasowało do 10802, 10805 i 10808). Oddzielaj numer grupy wyszukiwania od numeracji tła. W teście użyto dwucyfrowego zakresu pozycji zamiast globalnego numeru wiersza.
Etap 43. Gitleaks rozpoznał losowy sufiks nazwy raportu po skrócie API jako klucz. Do dziennika wpisuj nazwę testu i poziom systemu bez losowych identyfikatorów plików.
Etap 44. Szybkie zmiany opcji mogły użyć maski sprzed odświeżenia Compose. Odczytuj bieżący wybór z mapy przy każdym kliknięciu i testuj trzy akcje w jednej klatce. Przy odtwarzaniu Bundle zamknij poprzednie okno przed sprawdzeniem blokady, ponieważ wspólne drzewo semantyki obejmuje także poprzedni dialog.
Etap 44. Lint wykrył wywołanie publicznego API Content Capture z progiem 29 zamiast 30. Stosuj próg 30 dla tego wywołania, a wyłączenie zapisu, autouzupełniania i uczenia klawiatury na wszystkich obsługiwanych wersjach.
