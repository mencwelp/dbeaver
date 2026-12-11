# Lokalne zmiany DBeaver i ochrona przy aktualizacjach

## Stan odniesienia

Inwentaryzacja z 10 grudnia 2026 r. dotyczy lokalnego katalogu roboczego.
Branch `devel` i ostatnio pobrany `origin/devel` wskazywały commit
`9bbe6c4cce`. **Nie wykonano nowego fetch**: zdalne repozytorium mogło od
tego czasu zostać zaktualizowane.

Przed dodaniem tej dokumentacji było 29 zmodyfikowanych plików śledzonych,
64 pliki nieśledzone i brak zmian w indeksie. Ten dokument oraz odwołanie
w `AGENTS.md` są kolejnymi zmianami lokalnymi. Lista opisuje stan w chwili
inwentaryzacji, nie ustala autorstwa poszczególnych zmian i może się zestarzeć.

11 grudnia 2026 r. przygotowano branch `personal-customizations` na podstawie
`c5af6f77b1` z oficjalnego `devel`. Upstream przeniósł `DBVUtilsTest.java` do
`test\org.jkiss.dbeaver.model.test`; zmiany testu zachowano w nowej lokalizacji.
Przed aktualizacją utworzono dodatkowy stash zabezpieczający
`67b6e4dba8dcff847c45c8792d47ab5da3ae712d`, nie usuwając starszego stasha.
Poniższy szczegółowy wykaz jest historyczną inwentaryzacją sprzed tej aktualizacji.

**To nie jest kopia zapasowa.** Ani zmodyfikowane pliki śledzone, ani pliki
nieśledzone nie są zabezpieczone przez samą obecność tego opisu. Zainstalowana
aplikacja i jej kopia nie zastępują kopii kodu źródłowego. Zachowaj również
niniejszy dokument oraz zmianę w `AGENTS.md`.

## Instrukcja dla kolejnego agenta

1. Przed zmianą brancha, aktualizacją, scaleniem lub rebase odczytaj aktualny
   `git status --short --branch --untracked-files=all`, `git diff`,
   `git diff --cached` i `git stash list`. Porównaj stan z niniejszą listą.
   `git diff` i zwykły patch **nie zawierają** plików nieśledzonych.
2. Zapytaj użytkownika, czy pracować na osobnym branchu czy na aktualnym
   branchu, zanim utworzysz commit lub zmienisz branch. Ustal i wykonaj
   zatwierdzony sposób zachowania **całej zawartości** zmienionych plików
   śledzonych, indeksu oraz plików nieśledzonych. Sprawdź odtworzenie i
   kompletność kopii przed ryzykowną operacją. Nie umieszczaj sekretów w Git.
   Pliki ignorowane, ustawienia aplikacji, workspace i dane poza repozytorium
   nie są objęte zwykłym `git stash --include-untracked`; traktuj je osobno
   i nie kopiuj ich automatycznie.
3. Nie wykonuj `git reset --hard`, `git clean`, wymuszonej zmiany brancha ani
   usuwania zmian. Nie wykonuj `stash pop`, `drop` ani `clear` bez wyraźnej
   zgody. Zachowaj każdy istniejący stash; nowy stash zmienia numerację, więc
   identyfikuj stary także po hashu. Nie zakładaj, że stash zawiera bieżące
   pliki nieśledzone. Nie przywracaj go w ciemno: może zawierać inne wersje
   tych samych plików i dane wymagające zachowania poufności.
4. Po zabezpieczeniu zmian pobierz aktualne referencje, sprawdź różnice z
   `origin/devel` i ustal zakres aktualizacji. Przed commitem użytkownik
   wymaga pobrania aktualnego kodu głównej gałęzi; w tym repozytorium nazywa
   się ona `devel`. Nie uruchamiaj `pull --rebase` na brudnym katalogu jako
   skrótu zastępującego zabezpieczenie plików i uzgodnienie brancha.
5. Przenoś zmiany świadomie wraz z manifestami, `plugin.xml`, lokalizacjami,
   testami, POM-ami i feature. Jeśli upstream wprowadził równoważne funkcje,
   porównaj zachowanie i uzgodnij rozwiązanie konfliktów; nie zastępuj
   automatycznie wersji użytkownika ani upstreamu. Po zakończeniu ponownie
   porównaj wszystkie pliki, w tym nieśledzone i stan indeksu, oraz uruchom
   odpowiednie testy.
6. Nie odczytuj ani nie publikuj konfiguracji AWS, tokenów, haseł, danych
   połączeń ani zawartości użytkownika podczas testów. Używaj danych
   syntetycznych. Nie zamykaj działającego DBeavera i nie podmieniaj
   instalacji bez nowej zgody; zachowuj jego workspace, środowisko Java,
   dane i kopię poprzedniej instalacji.

## Przegląd funkcjonalny

### Przeglądarka Amazon S3

- Nawigator i menu S3, dodawanie/edycja/usuwanie połączeń, region i opcjonalny
  bucket, profil AWS lub klucze, a także konfigurowany AWS IAM Identity Center.
  Lista istniejących profili ładowana jest w tle z AWS CLI; nazwę można wpisać.
  Istniejący profil użytkownika zadziałał po ręcznym wpisaniu. Przyczyna
  wcześniejszego błędu osobnego kreatora SSO **nie została ustalona**.
- Drzewo bucketów, folderów i plików, stronicowanie z aktywacją „Load next
  page”, odświeżanie, informacje o obiekcie, pobieranie plików i folderów
  wraz z podfolderami.
- Rekurencyjne wyszukiwanie po prefiksie ścieżki względnej wobec folderu lub
  bucketa, płaska lista pasujących plików, stronicowanie i czyszczenie filtra.
  Liczenie obejmuje podfoldery i uwzględnia aktywny prefiks; może generować
  wiele żądań i opłaty. Wynik może się zmienić podczas liczenia.
- Tabelaryczny podgląd CSV, Parquet, JSON, JSONL/NDJSON, w tym CSV i JSON
  skompresowanych gzip; także XLSX, SQLite i DuckDB. Folderowy podgląd
  tabelaryczny obejmuje pliki bezpośrednio w folderze, nie podfoldery.
  S3 korzysta z AWS CLI, a zdalny podgląd tabel z DuckDB i jego rozszerzeń.
- Podgląd tekstu, SQL, JSON, XML i Markdown; PDF oraz JPEG, PNG, TIFF
  z nawigacją po stronach; uproszczony DOCX wyświetla tekst i tabele.
  Limity: tekst 4 MiB; dokumenty/obrazy 32 MiB, DOCX XML 4 MiB,
  obraz 40 megapikseli, do 1000 stron. Są też odrębne limity złożoności,
  danych i rozdzielczości. Nie zakładaj pełnego formatowania DOCX.
- S3 wykorzystuje nowe bundle CommonMark i PDFBox, deklaracje OSGi, feature,
  repozytorium Eclipse Orbit P2 oraz osobny fragment testowy UI. Nie pomijaj
  tych elementów przy przenoszeniu kodu.

### Snowflake

- Uwierzytelnianie OAuth: konfiguracja endpointu HTTPS, klienta, zakresu oraz
  wariantów `password` i `client_credentials`; przekazanie tokenu lub
  konfiguracji sterownikowi, obsługa wcześniejszych nazw właściwości i
  chronionych pól danych uwierzytelniających.
- Zmiana wykrywania uwierzytelniania hasłem przy ustawieniach providera.
- Zadanie `TRUNCATE TABLE` dla Snowflake z potwierdzeniem oraz odświeżeniem.
- Lokalizacje angielska i polska oraz testy OAuth i zadania truncate.

### Sztuczna inteligencja

- Lokalne integracje Google Gemini i Groq: klienci API, modele żądań i
  odpowiedzi, silniki, konfiguratory, rejestracje rozszerzeń oraz właściwości
  z obsługą bezpiecznego przechowywania tokenów.
- Obie integracje zgłaszają brak obsługi streamingu i obrazów. Obecność
  kodu Ollama w starszym stashu nie oznacza, że należy go bezwarunkowo
  przywrócić na aktualny kod upstreamu.

### Inne zmiany

- Wstępne wczytywanie metadanych kolumn dla zapisanych kompletnych wirtualnych
  kluczy przed odczytem wyników w trybie cache-only; testy `DBVUtilsTest`.
- `tools\build.cmd`: wykrywanie lokalnego JDK 25, użycie `dbeaver-common`,
  pobranie `datadam-api` przy jego braku i zmiana profili budowania.
- Konfiguracja testów bezpieczeństwa Windows i fragmentu testowego S3.

## Śledzone pliki zmodyfikowane przed powstaniem dokumentu: 29

Ścieżki są względne wobec katalogu repozytorium:

```text
features\org.jkiss.dbeaver.db.feature\feature.xml
plugins\org.jkiss.dbeaver.ext.duckdb.ui\META-INF\MANIFEST.MF
plugins\org.jkiss.dbeaver.ext.duckdb.ui\build.properties
plugins\org.jkiss.dbeaver.ext.duckdb.ui\plugin.xml
plugins\org.jkiss.dbeaver.ext.duckdb\META-INF\MANIFEST.MF
plugins\org.jkiss.dbeaver.ext.snowflake.ui\build.properties
plugins\org.jkiss.dbeaver.ext.snowflake.ui\plugin.xml
plugins\org.jkiss.dbeaver.ext.snowflake.ui\src\org\jkiss\dbeaver\ext\snowflake\ui\config\SnowflakeAuthSnowflakeConfigurator.java
plugins\org.jkiss.dbeaver.ext.snowflake.ui\src\org\jkiss\dbeaver\ext\snowflake\ui\internal\SnowflakeMessages.java
plugins\org.jkiss.dbeaver.ext.snowflake.ui\src\org\jkiss\dbeaver\ext\snowflake\ui\internal\SnowflakeResources.properties
plugins\org.jkiss.dbeaver.ext.snowflake.ui\src\org\jkiss\dbeaver\ext\snowflake\ui\internal\SnowflakeResources_pl.properties
plugins\org.jkiss.dbeaver.ext.snowflake\OSGI-INF\l10n\bundle.properties
plugins\org.jkiss.dbeaver.ext.snowflake\OSGI-INF\l10n\bundle_pl.properties
plugins\org.jkiss.dbeaver.ext.snowflake\plugin.xml
plugins\org.jkiss.dbeaver.ext.snowflake\src\org\jkiss\dbeaver\ext\snowflake\model\SnowflakeDataSource.java
plugins\org.jkiss.dbeaver.ext.snowflake\src\org\jkiss\dbeaver\ext\snowflake\model\auth\AuthModelSnowflakeCredentials.java
plugins\org.jkiss.dbeaver.ext.snowflake\src\org\jkiss\dbeaver\ext\snowflake\model\auth\SnowflakeAuthModelSnowflake.java
plugins\org.jkiss.dbeaver.model.ai\META-INF\MANIFEST.MF
plugins\org.jkiss.dbeaver.model.ai\plugin.xml
plugins\org.jkiss.dbeaver.model\src\org\jkiss\dbeaver\model\virtual\DBVUtils.java
plugins\org.jkiss.dbeaver.ui.ai\plugin.xml
plugins\org.jkiss.dbeaver.ui.editors.data\src\org\jkiss\dbeaver\ui\controls\resultset\ResultSetJobDataRead.java
pom.xml
test\org.jkiss.dbeaver.ext.snowflake.test\META-INF\MANIFEST.MF
test\org.jkiss.dbeaver.test.platform\META-INF\MANIFEST.MF
test\org.jkiss.dbeaver.test.platform\pom.xml
test\org.jkiss.dbeaver.test.platform\src\org\jkiss\dbeaver\model\virtual\DBVUtilsTest.java
test\pom.xml
tools\build.cmd
```

## Pliki nieśledzone przed powstaniem dokumentu: 64

W każdej grupie nazwy są względne wobec podanego katalogu. Nie pomijaj ich
podczas zabezpieczania zmian.

```text
plugins\org.jkiss.dbeaver.ext.duckdb.ui\OSGI-INF\l10n\
  bundle.properties
  bundle_pl.properties

plugins\org.jkiss.dbeaver.ext.duckdb.ui\src\org\jkiss\dbeaver\ext\duckdb\ui\s3\
  S3BrowserMenu.java
  S3ConnectionDialog.java
  S3DocumentEditor.java
  S3FileActions.java
  S3MarkdownEditor.java
  S3Messages.java
  S3Messages.properties
  S3Messages_pl.properties
  S3NavigatorExtender.java
  S3Node.java
  S3OpenBrowserHandler.java
  S3PreviewEditor.java
  S3Store.java
  S3TextEditor.java

plugins\org.jkiss.dbeaver.ext.duckdb\src\org\jkiss\dbeaver\ext\duckdb\s3\
  S3Client.java
  S3Connection.java
  S3CredentialStore.java
  S3Credentials.java
  S3DocumentPreview.java
  S3Downloads.java
  S3LocalPreview.java
  S3MarkdownPreview.java
  S3Preview.java
  S3SsoConfig.java
  S3TextPreview.java

plugins\org.jkiss.dbeaver.ext.snowflake.ui\OSGI-INF\l10n\
  bundle.properties
  bundle_pl.properties

plugins\org.jkiss.dbeaver.ext.snowflake\src\org\jkiss\dbeaver\ext\snowflake\
  model\auth\SnowflakeOAuthSettings.java
  model\auth\SnowflakeOAuthTokenClient.java
  tasks\SnowflakeToolTableTruncate.java

plugins\org.jkiss.dbeaver.model.ai\src\org\jkiss\dbeaver\model\ai\engine\gemini\
  GeminiClient.java
  GeminiCompletionEngine.java
  GeminiConstants.java
  GeminiProperties.java
  dto\GeminiCandidate.java
  dto\GeminiContent.java
  dto\GeminiPart.java
  dto\GeminiRequest.java
  dto\GeminiResponse.java
  dto\GenerationConfig.java

plugins\org.jkiss.dbeaver.model.ai\src\org\jkiss\dbeaver\model\ai\engine\groq\
  GroqClient.java
  GroqCompletionEngine.java
  GroqConstants.java
  GroqProperties.java
  dto\GroqMessage.java
  dto\GroqModelsResponse.java
  dto\GroqRequest.java
  dto\GroqResponse.java

plugins\org.jkiss.dbeaver.ui.ai\src\org\jkiss\dbeaver\ui\ai\engine\
  gemini\GeminiConfigurator.java
  groq\GroqConfigurator.java

test\org.jkiss.dbeaver.ext.duckdb.ui.test\
  META-INF\MANIFEST.MF
  build.properties
  pom.xml
  src\org\jkiss\dbeaver\ext\duckdb\ui\s3\S3NodeOpenTest.java

test\org.jkiss.dbeaver.ext.snowflake.test\src\org\jkiss\dbeaver\ext\snowflake\
  model\auth\SnowflakeOAuthTest.java
  tasks\SnowflakeToolTableTruncateTest.java

test\org.jkiss.dbeaver.test.platform\src\org\jkiss\dbeaver\ext\duckdb\s3\
  S3BrowserTest.java
  S3CredentialStoreTest.java
  S3DocumentPreviewTest.java
  S3ExpandedPreviewTest.java
  S3ManagedSsoTest.java
  S3MarkdownPreviewTest.java
```

## Istniejący stash

W chwili inwentaryzacji istniał `stash@{0}`, opisany jako
`Preserve local changes before devel update 2026-12-08`, o identyfikatorze
`3932ecb7ed584b24a5829f3c6ad16f04b391d4d1`. Zawiera m.in. starsze pliki
Gemini, Groq i Ollama, zmiany Snowflake, kopie plików i `out.txt`.
Nie badano treści `out.txt`; może zawierać dane wymagające ochrony.
Nie jest to kompletna kopia obecnych zmian S3 i nie wolno go automatycznie
usuwać ani nakładać na bieżący katalog.

## Ostatnia znana weryfikacja i instalacja

Produkt zbudowany 10 grudnia 2026 r. przeszedł `verify` z wybranymi testami
S3: 40 testów modelu i 6 testów fragmentu UI. Syntetyczne pliki gzip odczytano
rzeczywistym DuckDB. Nie oznacza to wykonania pełnego zestawu testów całego
repozytorium, testów wszystkich dostawców AI ani potwierdzenia działania
zarządzanego kreatora SSO. Zainstalowano lokalnie wersję
`26.3.1.202612101514`; poprzednią instalację zachowano osobno. Instalacja nie
jest repozytorium źródłowym ani kopią stasha.

11 grudnia, po aktualizacji brancha do `c5af6f77b1` i zależności
`datadam-api` do `2a482d2`, ponownie przeszedł `verify` z wybranymi testami
S3, Snowflake i wirtualnych kluczy. Nie jest to pełny zestaw testów projektu.
