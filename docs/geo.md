# Geo

Funkcja **Geo** aplikacji PhotoCleaner – do połączenia aplikacji była osobnym projektem GeoFinder.
Kod: `app/src/main/java/pl/przeor/photocleaner/geo/`, testy:
`app/src/test/java/pl/przeor/photocleaner/geo/`. Budowanie i wersje bibliotek opisuje
[README](../README.md).

W wybranym katalogu **i wszystkich jego
podkatalogach** znajduje zdjęcia i filmy **bez geolokalizacji** (albo z pozycją `0, 0`) i uzupełnia
pozycję GPS na podstawie podobnego pliku z tego samego drzewa katalogów. Kopiowana jest **wyłącznie pozycja GPS** – data wykonania i pozostałe
metadane pliku nie są zmieniane. Dla każdego pliku użytkownik dostaje dwie niezależne listy
propozycji – do **czterech po nazwie i czasie** oraz do **czterech po wyglądzie** – i decyduje:
**Match** (skopiuj pozycję z propozycji), **Set on map** (wskaż pozycję ręcznie na mapie) albo
**Skip** (pomiń).

Interfejs jest po angielsku; ten dokument podaje nazwy przycisków i etykiet tak, jak
widać je na ekranie.

Mechanizm odczytu GPS i dopasowywania plików jest wzięty z projektu LightCleaner; różnica polega
na tym, że Geo nie zakłada żadnego układu podkatalogów (takiego jak `_lightroom` / `_raw`):
wybrany katalog ze wszystkimi podkatalogami to jeden zbiór plików. Niczego nie przenosi ani nie
zmienia nazw – modyfikuje wyłącznie metadane w miejscu.

## Jak działa

1. **Choose folder** – systemowy wybór folderu (Storage Access Framework). Dostęp jest
   zapamiętywany między uruchomieniami; aplikacja nie potrzebuje dostępu do całej pamięci.
2. **Scan folder** – aplikacja listuje pliki multimedialne w wybranym katalogu i we wszystkich jego
   podkatalogach, dowolnie głęboko. Katalogi ukryte (nazwa zaczyna się od kropki, np.
   `.thumbnails`) nie są przeszukiwane; podkatalog, którego nie da się odczytać, jest pomijany
   i policzony w podsumowaniu. Katalog, który dostawca dopiero wczytuje (dysk w chmurze
   odpowiada wtedy od razu tą częścią listy, którą już ma), nie jest brany za cały: aplikacja
   pyta o niego ponownie, aż lista będzie kompletna, najwyżej przez 30 sekund od pierwszego
   pytania – czas, który dostawca zużywa na odpowiedzi, też się liczy (`di/FolderListing`).
   Katalog, który w tym czasie się nie wczytał albo którego lista przyszła
   z błędem dostawcy, liczy się jak taki, którego nie da się odczytać – a nie jak katalog
   z mniejszą liczbą plików. Skan przerwany przez użytkownika (i diagnostyka przerwana zmianą
   katalogu albo nowym skanem) przestaje wtedy pytać i czekać: anulowanie jest sprawdzane przed
   każdym katalogiem, przed każdym pytaniem do dostawcy i przed każdym czekaniem. Katalog albo plik, który dostawca pokazuje w dwóch miejscach,
   liczy się raz. Ponowny skan najpierw zwalnia wyniki poprzedniego (pliki z sygnaturami
   wyglądu), żeby dwa zbiory nie leżały w pamięci naraz. Z każdego pliku aplikacja czyta pozycję GPS oraz datę wykonania (EXIF dla zdjęć, metadane MP4 dla wideo).
   Pozycja `0, 0` jest traktowana jak jej brak. Plik, którego metadanych nie udało się odczytać
   (nie otworzył się, nośnik zawiódł), to co innego niż plik bez pozycji: nie wiadomo, czy ją
   ma. Taki plik nie trafia do kolejki – zapis mógłby zastąpić pozycję, której nikt nie
   widział – i nie jest proponowany jako źródło; podsumowanie podaje, ile ich było.
   To samo dotyczy pliku, który dał się odczytać tylko w sposób, w jaki Android może ukryć
   pozycję: otwarcie tylko do odczytu pliku z pamięci telefonu (od Androida 10), gdy nie udało
   się ani otwarcie oryginału przez MediaStore, ani otwarcie do odczytu i zapisu. Jeśli taki
   odczyt nie znalazł pozycji (albo znalazł `0, 0`), nie wiadomo, czy plik jej nie ma – więc
   też nie trafia do kolejki i jest osobno policzony w podsumowaniu, z podpowiedzią, co zrobić
   (`MediaAccess.showsPosition`). Prawdziwa pozycja odczytana tą drogą jest brana normalnie,
   a plik dostawcy chmurowego, który oferuje tylko odczyt, jest czytany jak dotąd.
   Data służy wyłącznie do dopasowywania po czasie
   i do pokazania na ekranie przeglądu: jest brana z metadanych, a gdy jej tam nie ma, z nazwy
   pliku (`yyyyMMdd_HHmmss`). Aplikacja nigdy jej nie zapisuje.
3. Jeśli choć jeden plik wymaga uzupełnienia, skaner w drugiej fazie liczy dla każdego pliku
   **sygnaturę wyglądu** z miniatury (dla wideo – z klatki w 10 % długości): osadzenie z modelu
   neuronowego MobileNet V3 oraz klasyczne opisy kolorów, układu i krawędzi. Opis niżej.
4. Plik **do uzupełnienia** to każdy, któremu brakuje pozycji GPS (brak daty nie ma znaczenia).
   Dla niego aplikacja składa **dwie niezależne listy** propozycji z plików, które **mają pozycję
   GPS**, po maksymalnie 4 pozycje każda. Zarówno plik do uzupełnienia, jak i propozycja mogą
   leżeć w dowolnym katalogu przeszukanego drzewa – położenie nie wpływa na kolejność propozycji:

   **Po nazwie i czasie** – trzy poziomy, lepszy zawsze przed gorszym:
   * **podobna nazwa** – identyczna nazwa w innym podkatalogu (kopia lub eksport tego samego
     ujęcia), ten sam rdzeń z innym rozszerzeniem (`.jpg` ↔ `.dng`, `.mp4` ↔ `.jpg`),
     ten sam początek `yyyyMMdd_HHmmss` (`20240501_120000.jpg` ↔ `20240501_120000 (0).jpg`),
     rdzeń rozszerzony o separator i sufiks (`IMG_1234.jpg` ↔ `IMG_1234 (1).jpg`, `IMG_1234-edited.jpg`);
   * **czas ±30 s** – pliki wykonane maksymalnie 30 s przed lub po (czas z metadanych albo z nazwy
     pliku; data modyfikacji nie jest używana);
   * **najbliższy w czasie** – ostatnia deska ratunku, bez limitu odległości, z wyraźnym ostrzeżeniem.

   W obrębie poziomu pierwszeństwo ma ten sam typ (zdjęcie/wideo), potem najbliższa nazwa lub
   najmniejsza różnica czasu.

   **Po wyglądzie** – cztery pliki najbardziej podobne wyglądem (to samo miejsce, sceneria,
   budynek, pomieszczenie, tak samo ubrane osoby), od najbardziej podobnego. **Data i nazwa nie
   grają tu żadnej roli** – plik z zupełnie inną (np. błędną) datą albo bez daty i bez podpowiedzi
   w nazwie trafia na tę listę, jeśli tylko wygląda podobnie. Lista jest zawsze pełna, o ile
   przydatne pliki mają podgląd: pozycje poniżej 45 % podobieństwa są pokazywane jako **weak
   similarity** (na czerwono), a nie ukrywane, więc źle dobrany próg nigdy nie zostawia pustej
   listy. Obie listy są niezależne, więc ten sam plik może być na obu – chip dostaje wtedy dopisek
   „also by look” / „also by name/time”. Każda propozycja pokazuje procent podobieństwa
   wyglądu, gdy oba pliki mają miniaturę.
5. **Ekran przeglądu** pokazuje plik do uzupełnienia i wybraną propozycję (podgląd, nazwa, data,
   GPS, rozmiar) oraz dwa paski propozycji do przełączania: po nazwie i czasie oraz po wyglądzie.
   Gdy któryś z plików na ekranie leży w podkatalogu, obie karty pokazują też katalog pliku
   (względem wybranego; „main folder” to wybrany katalog), a chip propozycji z innego katalogu
   niż plik do uzupełnienia dostaje dopisek „folder: …”. Widok pełnoekranowy pokazuje całą ścieżkę.
   Ekran nie ma paska tytułowego i używa mniejszej czcionki niż reszta aplikacji, żeby podglądy były
   jak największe. Dwie karty z podglądami układają się tak, żeby pokazać jak najwięcej obrazu:
   zdjęcia pionowe stają obok siebie (także na telefonie trzymanym pionowo), poziome jedno nad
   drugim; decyzja zapada po zdekodowaniu miniatur na podstawie ich rzeczywistych proporcji
   (`CompareLayout`), a do tego czasu przyjmuje się zdjęcie pionowe.
   Dotknięcie podglądu otwiera **widok pełnoekranowy**: strona pierwsza to plik do uzupełnienia,
   kolejne to wszystkie propozycje, więc przesuwając palcem porównuje się kadry; zdjęcie powiększa
   się szczypnięciem lub podwójnym dotknięciem, film odtwarza przyciskiem, a propozycję można
   wybrać bez wychodzenia z widoku. Pod spodem jest napisane
   dokładnie, co zostanie zapisane.
   * **Match** – kopiuje pozycję GPS z propozycji do pliku i przechodzi do następnego. Data
     wykonania pliku nie jest zmieniana, nawet jeśli jej brakuje.
   * **Set on map** – otwiera mapę do ręcznego wskazania pozycji (opis niżej) i zapisuje ją do pliku.
   * **Skip** – następny plik bez zmian.
   * **Undo** – pojawia się obok komunikatu o wyniku po każdym zapisie i cofa go: plik wraca do
     stanu sprzed zapisu i jest pokazywany ponownie (opis w sekcji „Zapis metadanych”).
   * Plik, dla którego nie ma żadnej propozycji, też jest pokazywany – z samym podglądem
     i przyciskami **Set on map** i **Skip** – i policzony w podsumowaniu jako „Without proposals”.
   * Pliki w formacie bez obsługi zapisu (HEIC, DNG, MKV…) są pomijane automatycznie i policzone
     w podsumowaniu.
6. **Podsumowanie**: ile plików było w katalogu i podkatalogach, ile podkatalogów przeszukano,
   ile plików bez GPS, ile uzupełniono, pominięto, bez propozycji, bez obsługi zapisu.

## Podobieństwo wyglądu

Porównanie **liczone jest w całości na urządzeniu**, nie wymaga połączenia z internetem i składa
się z dwóch silników (statystyki użycia, które domyślnie wysyła biblioteka MediaPipe, są
wyłączone – zob. [Dostęp do sieci](#dostęp-do-sieci)). Oba dostają tę samą miniaturę (podgląd dostawcy dokumentów, w razie potrzeby zdekodowany
obraz lub klatka wideo w 10 % długości), nie większą niż 512 px.

### Silnik 1 – model neuronowy (MediaPipe Image Embedder)

Z miniatury powstaje wektor osadzenia (1280 liczb) z modelu **MobileNet V3 large** uruchamianego
przez `com.google.mediapipe:tasks-vision`. Wektory dwóch zdjęć tego samego rodzaju sceny – ta sama
elewacja, ta sama kuchnia, ta sama plaża, osoby w tych samych ubraniach – mają wysokie podobieństwo
cosinusowe nawet przy innych kolorach i kadrze, czego klasyczne opisy nie potrafią.

* MediaPipe 1.x wymaga Androida 9 (API 28). Aplikacja nadal instaluje się na Androidzie 8
  (manifest nadpisuje to wymaganie), ale tam model nie jest w ogóle ładowany
  (`SemanticEmbedder.MIN_SDK`) i działa tylko silnik 2. Gdy model nie działa – z tego lub innego
  powodu – podsumowanie skanowania pokazuje „neural model unavailable – colors and layout only".
* Plik modelu: `app/src/main/assets/models/mobilenet_v3_large.tflite` (10,9 MB, float32, wejście
  224×224), pobrany z oficjalnego zoo modeli MediaPipe:
  `https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_large/float32/1/mobilenet_v3_large.tflite`
  (licencja Apache 2.0). Lżejsza alternatywa to `mobilenet_v3_small` (4,1 MB, 1024 liczb) – wystarczy
  podmienić plik i stałą `SemanticEmbedder.MODEL_ASSET`.
* Osadzenia sieci tego typu nigdy nie są ortogonalne – nawet niepowiązane zdjęcia mają sporo
  wspólnego cosinusa. Dlatego cosinus jest przeskalowany: `COSINE_FLOOR` = 0,45 oznacza „bez
  związku”, `COSINE_CEILING` = 0,90 „ta sama scena” (`VisualSimilarity`). Te dwie stałe są miejscem
  do strojenia na własnych zdjęciach.
* Gdy modelu nie da się załadować (brak pliku, nieobsługiwana architektura procesora), aplikacja
  bez błędu przechodzi na sam silnik 2; podsumowanie i opis propozycji to pokazują.
* Przycisk **„Look diagnostics”** na pierwszym ekranie Geo analizuje próbkę plików (do 6 zdjęć
  i 2 filmów) dokładnie tak jak skan i wypisuje: czy model się załadował i w jakim czasie, skąd
  wzięto podgląd każdego pliku (provider thumbnail, ImageDecoder, video frame; na Androidzie 8,
  gdzie nie ma ImageDecodera – BitmapFactory) i jak długo to
  trwało, oraz dla każdej pary surowy cosinus osadzeń, wynik modelu po przeskalowaniu, wynik
  klasyczny i łączny. Tekst da się zaznaczyć i skopiować – to dane do strojenia progów.

### Silnik 2 – klasyczne opisy obrazu

Z miniatury powstaje obraz roboczy 64×64, a z niego cztery opisy (`vision/SignatureExtractor`):

| opis | co łapie | porównanie |
|---|---|---|
| histogram HSV (196 koszyków) + profil samych barw | jakie kolory są w kadrze, niezależnie od miejsca: ten sam pokój, te same ubrania, ta sama roślinność lub elewacja | przecięcie histogramów |
| układ kolorów – średnie Y/Cb/Cr w siatce 8×8 (luminancja względem średniej zdjęcia) | gdzie te kolory są: niebo nad łąką, ciemna szafa z lewej, okno z prawej | średnia różnica (luminancja i chrominancja osobno) |
| histogram orientacji krawędzi w siatce 4×4 | struktura: pionowe linie budynku, horyzont, wnętrze kontra natura | przecięcie histogramów |
| dHash 64-bitowy | niemal identyczne kadry (serie, ponowny eksport) | odległość Hamminga |

Wynik klasyczny to ważona suma (kolory 35 %, układ 30 %, krawędzie 20 %, struktura 15 %).

### Wynik łączny

Gdy oba pliki mają osadzenie: **55 % silnik neuronowy + 45 % silnik klasyczny**; w przeciwnym
razie sam silnik klasyczny. Orientacyjnie: niepowiązane zdjęcia wypadają w okolicy 10–35 %, to samo
miejsce sfotografowane jeszcze raz 50–80 %, serie i kopie powyżej 85 %. Granica „słabego podobieństwa”
na liście „po wyglądzie” to 45 % (`VisualSimilarity.THRESHOLD`); lista zawsze pokazuje cztery
najbardziej podobne pliki, próg decyduje tylko o oznaczeniu. Ekran przeglądu pokazuje wynik łączny oraz osobno
wynik modelu i opisów klasycznych.

Ograniczenia: osadzenia MobileNet opisują *rodzaj* sceny, nie tożsamość obiektu – inny kościół
w podobnym stylu też dostanie wysoki wynik, a to samo miejsce nocą i w dzień – niższy. Dlatego
ekran przeglądu zawsze pokazuje oba podglądy i procent, a użytkownik decyduje. Sygnatura zajmuje
ok. 7 kB na plik; faza analizy wyglądu wydłuża skan (kilkadziesiąt milisekund na zdjęcie, więcej na
wideo; model liczy jeden plik naraz) i jest pomijana, gdy w katalogu nie ma nic do uzupełnienia.
Pliki, których nie da się podejrzeć, po prostu nie biorą udziału w tym poziomie.

## Odczyt geolokalizacji a uprawnienia

Od Androida 10 system **ukrywa (redaguje) lokalizację** w plikach przekazywanych aplikacjom bez
uprawnienia `ACCESS_MEDIA_LOCATION`, a od Androida 12 dotyczy to także plików otwieranych tylko do
odczytu przez wybór katalogu (SAF). Bez tego uprawnienia każdy plik wygląda, jakby nie miał GPS.
Dlatego aplikacja:

* prosi przy pierwszym skanowaniu o dostęp do zdjęć i filmów oraz lokalizacji w multimediach
  (pierwszy ekran Geo pokazuje stan uprawnienia i pozwala je nadać);
* czyta metadane trzema drogami, w kolejności: oryginał przez MediaStore (wymaga uprawnienia),
  otwarcie przez SAF w trybie `rw` (omija warstwę redagującą), zwykłe otwarcie `r`;
* ma przycisk **„GPS read diagnostics”**, który dla kilku plików pokazuje, co każda droga widzi.
  Raport tej diagnostyki i „Look diagnostics” dotyczy folderu, dla którego ją uruchomiono:
  wybranie innego folderu albo rozpoczęcie skanu przerywa ją, a raport, który przyszedłby po
  czasie, nie jest pokazywany.

Deklaracja obsługi HEVC/HDR (`res/xml/media_capabilities.xml`) zapobiega transkodowaniu wideo
przez system przy samym odczycie metadanych lub klatki podglądu.

## Zapis metadanych

Zapisywana jest **tylko pozycja GPS**. Data wykonania i pozostałe tagi pliku docelowego zostają
nietknięte – także wtedy, gdy plik nie ma daty, a propozycja ją ma.

* **Zdjęcia (JPEG, PNG, WebP)** – przez `androidx.exifinterface`. Gdy źródłem jest zdjęcie, tagi
  pozycji są kopiowane dosłownie: szerokość, długość i wysokość, każda ze swoim oznaczeniem
  (półkula, poziom odniesienia). Nic więcej z bloku GPS źródła nie jest przenoszone. Kierunek
  aparatu, prędkość, DOP i metoda wyznaczenia pozycji opisują tamto jedno ujęcie, a nie miejsce,
  więc plik docelowy zachowuje własne. Z tego samego powodu pomijane są znaczniki czasu GPS
  (`GPSDateStamp`, `GPSTimeStamp`): opisują chwilę wykonania pliku źródłowego, a żadna data pliku
  docelowego nie jest zmieniana.
  Gdy źródłem jest film, pozycja jest zapisywana z wartości sparsowanych. Po zapisie plik jest
  ponownie odczytywany i musi podawać dokładnie zatwierdzoną pozycję (z tolerancją ok. 10 cm,
  bo EXIF trzyma stopnie, minuty i ułamki sekund). Pozycja zatwierdzona przez użytkownika
  zastępuje to, co plik miał w tagach pozycji (`0, 0`, resztki po innym programie, inną
  wysokość), tak samo jak w filmie. Gdy nowa pozycja nie ma wysokości, wysokość pozostała
  w pliku jest usuwana: nie zmierzono jej w nowym miejscu, a następny skan czytałby ją jako
  część tej pozycji i kopiował dalej do innych plików. Po zapisie sprawdzane jest i miejsce,
  i wysokość (ta sama albo żadna). `0, 0` w pliku nigdy nie uchodzi za zapisaną pozycję,
  także wtedy, gdy zatwierdzona leży tuż obok – i samo `0, 0` nie jest zapisywane jako pozycja.
  HEIC/DNG można odczytać, ale nie zapisać (ograniczenie biblioteki).
* **Filmy (MP4, MOV, 3GP)** – jak robią to aparaty Androida: atom `©xyz` (ciąg ISO 6709, np.
  `+52.2297+021.0122/`) w `moov/udta`. Przepisywany jest tylko atom `moov`; dane wideo nie są
  rekodowane ani przesuwane, a nagłówki z datą (`mvhd`, `tkhd`, `mdhd`) nie są modyfikowane.
  Atom przechowuje pozycję z dokładnością do czterech miejsc po przecinku (ok. 10 m) i bez
  wysokości. Po zapisie aplikacja pokazuje i pamięta pozycję taką, jaka trafiła do pliku
  (`Mp4GpsWriter.stored`), a nie tę, o którą poproszono. Pozycja, która po zaokrągleniu
  dałaby `0, 0` – dla aplikacji „brak pozycji” – jest odrzucana, zanim cokolwiek zostanie
  zapisane.
  Obsługiwane układy:
  * `moov` na końcu pliku – przepisywany jest sam koniec pliku;
  * `moov` przed `mdat` z atomem `free` – zmianę rozmiaru pochłania `free`;
  * `moov` przed `mdat` bez `free` (typowe dla filmów z komunikatorów) – nowy `moov` trafia za dane
    wideo, a stary zostaje zamieniony w atom `free`. Dane wideo zostają na miejscu, więc tabele
    `stco`/`co64` pozostają poprawne; plik rośnie o rozmiar starego `moov` i przestaje być
    „faststart” (ma znaczenie tylko przy odtwarzaniu w trakcie pobierania z sieci).
    Stary `moov` należy do zapisu w całości, choć zmieniają się w nim tylko cztery bajty typu.
    Cofnięcie robi z niego z powrotem nagłówek, z którego film jest odtwarzany, więc jest
    kopiowany przed zapisem, sprawdzany przed cofnięciem i przywracany przy cofnięciu. Gdyby
    do zapisu należał sam typ, to, co inny program zrobiłby w międzyczasie z resztą starego
    nagłówka, wróciłoby po cofnięciu jako nagłówek filmu.

  Pliki fragmentowane (`moof`) w tym ostatnim układzie są odrzucane – ich `moov` musi stać przed
  fragmentami. Odrzucany jest też plik, którego ostatni atom ma w nagłówku rozmiar 0, czyli
  „do końca pliku” (tak zapisują `mdat` niektóre rejestratory), gdy nowy `moov` miałby trafić
  za niego: stałby się częścią tego atomu i żaden odtwarzacz by go nie znalazł. Gdy nowy `moov`
  trafia przed taki atom albo zmianę pochłania `free`, zapis działa jak zwykle.

Ręcznie wskazana pozycja (**Set on map**) jest zapisywana tą samą drogą: do zdjęcia jako tagi
szerokości i długości EXIF, do filmu jako atom `©xyz`.

Tuż przed zapisem aplikacja czyta pozycję z samego pliku – przez to samo otwarcie do odczytu
i zapisu, przez które pójdzie zapis, więc nic nie jest z niego usuwane. Jeśli plik ma prawdziwą
pozycję, o której skan nie wiedział (dostał plik z wyzerowaną lokalizacją albo odczyt zawiódł),
zapis jest odrzucany z komunikatem i prośbą o ponowne przeskanowanie folderu: inaczej prawdziwa
pozycja zostałaby zastąpiona, zanim ktokolwiek ją zobaczył. W filmie sprawdzane są wszystkie
atomy `©xyz`, które zapis usuwa (`Mp4GpsWriter.positionHeld`), a nie tylko pierwszy: pusty albo
zerowy atom nie zasłania prawdziwej pozycji w następnym. Pozycji zapisanej inaczej – pod kluczem
QuickTime `com.apple.quicktime.location.ISO6709` – zapis nie rusza, więc jej nie sprawdza.

Wiersz pod propozycjami mówi, co **Match** zapisze. Dla filmu pokazuje pozycję taką, jaką film
przechowa (cztery miejsca po przecinku, bez wysokości), a nie pozycję zdjęcia-źródła. Gdy
pozycja po zaokrągleniu dałaby w filmie `0, 0`, wiersz to wyjaśnia, a **Match** jest
wyłączony – zostaje inna propozycja albo mapa.

Żadna z operacji nie przenosi ani nie zmienia nazw plików.

**Data modyfikacji pliku.** Sam zapis ustawia systemową datę modyfikacji pliku na bieżącą chwilę.
Galerie datują według niej filmy (Galeria Samsung) i zdjęcia bez własnej daty, więc plik, który
dostał tylko pozycję, przeskakiwałby na „dzisiaj” – także taki, któremu datę poprawił wcześniej
Timeline. Dlatego tuż przed zapisem aplikacja odczytuje datę modyfikacji pliku
(`FileTimes.modified`), a po zapisie – już po zamknięciu pliku – ustawia ją z powrotem
(`FixOperations.keepModified`). Po cofnięciu plik jest bajt w bajt taki jak przed zapisem
i dostaje tę samą datę. Wyjątkiem jest cofnięcie, które wcześniej zostało przerwane i dokończone
bez udziału tego ekranu (na przykład przez Timeline przed jego własnym zapisem): od tego czasu
do pliku mogło zostać zapisane coś, co ustawiło własną datę, więc aplikacja jej nie rusza.

Działa to tak samo jak w Timeline: plik musi leżeć w pamięci urządzenia albo na karcie (ma
zwykłą ścieżkę), a aplikacja musi mieć „Dostęp do wszystkich plików”, nadawany z ekranu
Timeline. Bez tego data modyfikacji zostaje taka, jaką ustawił zapis, i nie jest to zgłaszane
przy każdym pliku. Gdy aplikacja miała co przywrócić, a to się nie udało, wiersz wyniku to
mówi. Daty nie przywraca zapis, który się nie powiódł i został wycofany, ani naprawa
przerwanego zapisu przy starcie: plik jest wtedy taki jak przedtem, ale z datą tej operacji.

Duplikaty rozpoznają zmieniony plik po rozmiarze i dacie modyfikacji, a zapis pozycji może
zostawić jedno i drugie bez zmian. Po zapisie i po cofnięciu Geo kasuje więc wpis tego pliku
w pamięci Duplikatów (`ScanEngine.forget`), a następny skan czyta plik od nowa. Inne programy,
które poznają zmianę po dacie modyfikacji (część narzędzi do kopii zapasowych), mogą jej nie
zauważyć.

### Zabezpieczenie zapisu i cofanie

Każdy zapis jest odwracalny i sprawdzany:

1. **Kopia przed zapisem.** Zanim plik zostanie dotknięty, aplikacja zapisuje u siebie wszystko,
   co potrzebne do jego odtworzenia: dla zdjęcia całą kopię oryginału, dla filmu oryginalne bajty
   tych fragmentów, które się zmienią (atom `moov` i ewentualny koniec pliku – nigdy dane wideo).
   Kopie leżą w prywatnym katalogu aplikacji, który nie trafia do kopii zapasowej w chmurze.
   Obok kopii aplikacja odkłada to, co zapis ma zostawić w pliku (nową wersję zdjęcia albo nowe
   bajty zmienianych fragmentów filmu), oraz pieczęć: rozmiary i skróty SHA-256 obu. Dla filmu
   pieczęć zawiera też to, po czym film da się potem rozpoznać: skrót próbki tego, czego zapis
   nie dotyka (`di/ContentSample`), i przedział rozmiarów, jakie plik może mieć w trakcie
   zapisu. Opis wpisu mówi, że wpis ma pieczęć, więc wpis, który ją stracił, jest uszkodzony –
   a nie „starego typu”.
   Zdjęcie jest tuż przed nadpisaniem porównywane jeszcze raz z kopią oryginału: przygotowanie
   nowej wersji trwa, a blokada aplikacji nie zatrzymuje innych programów. Gdy plik w tym
   czasie się zmienił, nic nie jest zapisywane – ani nowa wersja, ani kopia, która cofnęłaby
   cudzą zmianę – a komunikat prosi o ponowienie.
2. **Kontrola po zapisie.** Plik jest odczytywany z powrotem i porównywany bajt po bajcie z tym,
   co miało zostać zapisane; w filmie dodatkowo odczytywana jest zapisana pozycja.
3. **Wycofanie przy błędzie.** Gdy zapis albo kontrola się nie powiedzie, oryginał jest od razu
   przywracany, a komunikat błędu mówi, że plik jest taki jak przedtem.
4. **Wycofanie po przerwaniu.** Gdy aplikacja zostanie zabita w trakcie zapisu albo przywracanie
   też się nie uda, kopia zostaje. Przy następnym uruchomieniu aplikacja sama przywraca oryginał
   – od razu przy starcie, zanim otworzy się którakolwiek funkcja (`di/StartupRecovery`) –
   i informuje o tym na pierwszym ekranie Geo; to samo robi przed kolejnym zapisem do tego pliku.
   Z kilku niedokończonych zapisów jednego pliku najpierw wycofywany jest najpóźniejszy, bo
   każda kopia zawiera plik takim, jakim zastał go jej zapis; gdy to się nie uda, wcześniejsze
   czekają na następny start. Czekają także wtedy, gdy późniejszy zapis udało się wycofać, ale
   jego kopii nie da się usunąć: przy następnym starcie zostanie wycofany jeszcze raz, więc
   wcześniejszy, przywrócony już dziś, zostałby wtedy nadpisany.

   **Gdy nie da się odczytać samego magazynu kopii.** Kompletna kopia niedokończonego zapisu
   nie jest kasowana także wtedy, gdy jej opisu (do którego pliku należy) nie da się odczytać;
   aplikacja o tym informuje. Rozróżnia przy tym dwa przypadki. Opis uszkodzony na stałe
   niczego nie mówi i nikogo nie wstrzymuje: kopia zostaje i jest zgłaszana przy każdym
   starcie. Opis, którego nie da się odczytać *w tej chwili* (błąd odczytu), może dotyczyć
   każdego pliku, więc dopóki się nie odczyta, żaden zapis – pozycji ani daty – nie jest
   wykonywany, a wcześniejsze niedokończone zapisy czekają razem z nim (późniejsze są
   wycofywane normalnie). Tak samo jest, gdy nie da się wylistować całego katalogu kopii: nie
   jest on wtedy uznawany za pusty, naprawa po starcie niczego nie rusza, a zapisy są
   odrzucane z komunikatem.

   **Co jest sprawdzane przed przywróceniem.** Po pierwsze, czy to, co odłożono, jest nadal
   tym samym (pieczęć). Kopia oryginału i nowa wersja są oceniane osobno: gdy jedna jest
   uszkodzona, druga może być jedyną całą. Po drugie, czy plik jest nadal tym, do którego
   zapis był robiony. Zdjęcie jest porównywane z obiema całymi wersjami: każdy jego bajt musi
   być bajtem oryginału albo nowej wersji, a długość musi leżeć między ich długościami – tak
   wygląda plik po zapisie przerwanym w dowolnym miejscu. Z filmu aplikacja ma tylko
   zmieniane fragmenty, a dwa filmy mogą mieć w nich te same bajty (w skrajnym przypadku
   zmieniają się cztery bajty nagłówka). Dlatego film musi mieć też tę samą próbkę reszty
   zawartości i rozmiar z zapisanego przedziału, a dopiero potem sprawdzane są same
   fragmenty.

   **Co się dzieje, gdy coś się nie zgadza.** Nic, co mogłoby jeszcze naprawić plik, nie jest
   wyrzucane:
   * plik został zastąpiony innym – zostaje nietknięty, zapis jest porzucany;
   * zdjęcie, uszkodzona jedna z dwóch wersji – jeżeli plik jest już w całości tą wersją,
     która ocalała, nie ma nic do zrobienia (oryginał: zapis się nie zaczął; nowa wersja:
     zapis się dokończył i zostaje). Zdjęcia zapisanego w połowie nie da się wtedy odróżnić
     od innego pliku, więc nic nie jest do niego zapisywane i zapis jest porzucany;
   * film, uszkodzona kopia oryginalnych fragmentów, a nowe fragmenty całe – próbka mówi, że
     to ten film, więc zapis jest **dokańczany** (film dostaje pozycję), bo tylko tak będzie
     znowu cały; aplikacja o tym informuje;
   * film, uszkodzone nowe fragmenty, a kopia oryginalnych cała – film jest przywracany z samej
     kopii;
   * film, uszkodzone jedno i drugie albo pieczęć – nic nie jest zapisywane.

   Porzucony zapis zdjęcia: kopia oryginału (albo to, co z niej zostało – komunikat mówi
   które) jest odkładana tam, gdzie użytkownik ją znajdzie; gdy kopia oryginału jest
   uszkodzona, a nowa wersja zdjęcia cała, odkładana jest także ona (`rewritten_<nazwa>`), bo
   może być jedynym całym egzemplarzem. Miejsce to `Pictures/PhotoCleaner recovered` (Galeria
   i każdy menedżer plików; na Androidzie 9 i starszych własny katalog aplikacji `recovered`) –
   szczegóły w `docs/timeline.md`, kod w `di/RecoveredFiles`. Gdy nie da się ich tam odłożyć,
   zostają w aplikacji do następnego startu. Porzucony zapis filmu: zapisane fragmenty same
   w sobie nic użytkownikowi nie dadzą, ale mogą być jedynym śladem oryginalnego nagłówka,
   więc nie są kasowane – wpis trafia do kwarantanny w prywatnym katalogu aplikacji (zostaje
   na dysku, przestaje być niedokończonym zapisem i niczego nie blokuje; trzymanych jest 20
   najnowszych).

   **Plik skasowany po przerwanym zapisie.** Plik, którego nie da się otworzyć, jest z zasady
   tylko chwilowo niedostępny – karta jest wyjęta, dostawca nie odpowiada – i jego kopia czeka
   na następny start. Zapis jest porzucany dopiero wtedy, gdy dostawca mówi wprost, że pliku
   nie ma, a folder, przez który plik był otwierany, odpowiada – ta sama reguła co w Timeline
   (`timeline/io/Presence`). Kopia oryginału zdjęcia jest wtedy odkładana tak jak przy pliku
   zastąpionym innym, bo może być jedynym całym egzemplarzem. Zapisane fragmenty filmu są
   usuwane: bez filmu niczego już nie naprawią. Wcześniej taki zapis czekał bez końca – kopia
   zostawała w prywatnym katalogu aplikacji, a ten sam komunikat wracał przy każdym starcie.

   Kopie odłożone przez wcześniejszą wersję aplikacji nie mają pieczęci ani nowej wersji
   i są przywracane jak dotąd; rozpoznaje je opis bez numeru formatu.

   **Znacznik zakończenia i sprzątanie.** Zapis jest zakończony dopiero wtedy, gdy w katalogu
   kopii leży jego znacznik. Jeśli znacznika nie da się odłożyć (pełna pamięć), zapis jest od
   razu wycofywany, a komunikat mówi, że plik jest taki jak przedtem – bez tego aplikacja
   zgłosiłaby błąd, zostawiła nową pozycję w pliku i po cichu wycofała ją przy następnym
   starcie. Znacznikiem jest wyłącznie zwykły plik, i tak samo rozumieją to zapis, lista
   niedokończonych zapisów i sprzątanie: cokolwiek innego pod tą nazwą znaczy, że znacznika
   nie udało się odłożyć, a zapis – gdy nie dało się go też wycofać – pozostaje niedokończony
   i jego kopia nie zostanie sprzątnięta. Sprzątanie niepotrzebnych kopii przy starcie
   decyduje na podstawie jednego odczytu katalogu, bez czytania opisów, a kopię zakończonego
   zapisu usuwa przed jej znacznikiem. Gdy kopii usunąć się nie da, zostaje wszystko inne:
   znacznik (bez niego zakończony zapis wyglądałby na przerwany) i pieczęć (bez niej wpis
   wyglądałby na niesprawdzalny). Dotyczy to każdego kasowania wpisu, nie tylko sprzątania.
   Kopia nie jest przy tym kasowana wprost: najpierw jednym krokiem wraca pod nazwę, którą
   miała przed uzbrojeniem wpisu, potem znika pieczęć, a dopiero potem reszta. Dzięki temu
   wpis w trakcie kasowania w żadnej chwili nie wygląda jak wpis, któremu kopia zginęła
   (niżej) – zabicie aplikacji w tym momencie nie każe następnemu startowi porządkować
   jeszcze raz zapisu, który już został uporządkowany.

   **Kopia oryginału, która zniknęła.** Wpis, który został uzbrojony (ma pieczęć i opis),
   a nie ma już kopii oryginału, nadal jest niedokończonym zapisem: plik mógł zostać zapisany
   w połowie, a to, co leży obok kopii, może być jedynym, co go naprawi. Wcześniej taki wpis
   przestawał się liczyć, a sprzątanie przy starcie kasowało resztę – także całą nową wersję
   zdjęcia. Teraz jest traktowany jak wpis z uszkodzoną kopią: zdjęcie, które jest już
   w całości nową wersją, zostaje; przy zdjęciu zapisanym w połowie nowa wersja jest odkładana
   jako `rewritten_<nazwa>`, a komunikat mówi, że kopii oryginału nie ma; film jest
   dokańczany z nowych fragmentów, o ile próbka potwierdza, że to ten film. Do czasu
   uporządkowania do pliku nic nie jest zapisywane. Zakończony (sprawdzony) zapis, którego
   kopia zginęła, niczego nie wymaga – traci tylko możliwość cofnięcia – i jest sprzątany.
   Gdy po wycofaniu zapisu jego kopii nie da się usunąć, kolejny zapis do tego pliku jest
   odrzucany – inaczej następny start wycofałby „niedokończony” zapis jeszcze raz, na to, co
   zostanie zapisane teraz.
5. **Undo.** Ostatni zapis można cofnąć przyciskiem **Undo** obok komunikatu o wyniku (na ekranie
   przeglądu i na ekranie podsumowania) – plik wraca bajt w bajt do stanu sprzed zapisu,
   a aplikacja pokazuje go ponownie. Undo dotyczy tylko ostatniego zapisu i znika po **Skip**,
   po kolejnym zapisie i po ponownym uruchomieniu aplikacji. Przed cofnięciem aplikacja sprawdza,
   czy plik nadal zawiera to, co zostawił zapis (rozmiar i skrót SHA-256 zapisanych fragmentów:
   całego zdjęcia albo zmienionych części filmu). Jeśli coś go od tego czasu zmieniło – na
   przykład data ustawiona w Timeline – cofnięcie jest odrzucane, plik zostaje nietknięty,
   a przycisk znika: stare bajty nadpisałyby tę zmianę. Sprawdzana jest też pieczęć kopii:
   z uszkodzoną kopią cofnięcie jest odrzucane, zapis pozostaje zakończony, a przycisk znika –
   kolejna próba zastałaby tę samą uszkodzoną kopię (`undoStillPossibleAfter`). Kopia do Undo
   zajmuje w prywatnym katalogu miejsce na oryginał i na nową wersję zdjęcia.
   W filmie zmiana poza zapisanymi fragmentami (czyli poza atomem `moov`, na przykład w innym
   atomie dopisanym przez inny program) nie przeszkadza: cofnięcie przywraca tylko to, co
   zapis zmienił, a ta zmiana zostaje. Do zapisanych fragmentów należy też stary nagłówek
   zostawiony jako `free`, gdy nowy trafił na koniec pliku: zmiana w nim oznacza odmowę, bo
   cofnięcie zrobiłoby z niego nagłówek filmu. Próbka, po której film jest rozpoznawany, jest wtedy
   pobierana od nowa – z pliku, od którego cofnięcie się zaczyna – żeby cofnięcie przerwane
   w połowie dało się dokończyć przy następnym starcie.
   Cofnięcie, które nie udało się w połowie, zostawia przycisk **Undo**. Ponowne naciśnięcie
   najpierw porządkuje niedokończone zapisy tego pliku – a tym niedokończonym zapisem jest
   właśnie to cofnięcie – więc plik wraca do stanu sprzed zapisu i aplikacja zgłasza udane
   cofnięcie (wcześniej zgłaszała błąd „plik został zmieniony”, choć cofnięcie się udało).
   Jeśli kopia oryginału okazała się uszkodzona i zapis został zamiast tego dokończony,
   komunikat mówi, że pozycja została w pliku.
   To, co stało się z przerwanym cofnięciem, jest zapamiętywane dla tego konkretnego zapisu,
   dopóki aplikacja działa (`SafeWriter.undoOutcome`) – niezależnie od tego, kto je dokończył.
   Może to zrobić Timeline przed własnym zapisem do tego pliku, gdy ekran Geo jest zamknięty;
   po powrocie **Undo** od razu zgłasza udane cofnięcie, bez otwierania pliku (wcześniej
   kończyło się błędem „kopia zniknęła”, a przycisk zostawał na stałe). Gdy cofnięcie nie
   może się już udać – zapis został dokończony zamiast wycofany, plik został zastąpiony innym
   albo skasowany, albo kopia zniknęła – komunikat to mówi, a przycisk znika.
6. **Zaległe zapisy – w obie strony.** Timeline zapisuje do tych samych plików. Jeśli zostawił
   na pliku coś niedokończonego (zapis całego pliku albo przerwany zapis w miejscu), Geo
   porządkuje to przed własnym zapisem i przed cofnięciem. Tak samo Timeline, zanim zmieni
   datę albo cofnie zmianę, przywraca plik po zapisie pozycji, którego Geo nie zdołało ani
   dokończyć, ani wycofać (`timeline/PendingWrites.finish`, `geo/GeoBackups`) – inaczej kopia
   oryginału czekałaby w Geo i przy następnym starcie nadpisała zmianę zrobioną w Timeline.
   Plik jest rozpoznawany niezależnie od tego, przez który wybrany folder jest otwierany
   (`di/DocumentKey`): to samo zdjęcie otwarte przez `DCIM` i przez `DCIM/Camera` ma dwa
   różne adresy. Gdy porządkowanie się nie uda, nic nie jest zapisywane.
7. **Jeden zapis naraz.** Każdy zapis, cofnięcie i naprawa po starcie – w Geo i w Timeline –
   odbywa się pod jedną blokadą (`di/MediaWrites`), więc zapis rozpoczęty w jednej funkcji nie
   spotka się z zapisem drugiej na tym samym pliku.
8. **Skan nie zapamiętuje pliku odczytanego w trakcie zapisu.** Skany nie zapisują, ale
   zapamiętują to, co odczytały: na liście na ekranie albo w pamięci na następny raz. Skan
   Duplikatów działa w tle także wtedy, gdy na ekranie jest Geo albo Timeline, a ich skany
   trwają po przejściu do innej funkcji. Plik czytany w chwili, gdy jest zapisywany, jest
   w połowie stary, a w połowie nowy: może wyglądać na nieczytelny albo na plik bez pozycji
   czy daty. Dlatego każdy odczyt pliku w skanie – metadane i sygnatura wyglądu w Geo,
   metadane w Timeline, cechy obrazu w Duplikatach – przechodzi przez `MediaWrites.reading`.
   Odczyt najpierw czeka na trwający zapis, potem biegnie bez blokady (skany czytają kilka
   plików naraz i zapis nie może na nie czekać), a gdy w jego trakcie zaczął się jakikolwiek
   zapis, wynik – także błąd – jest odrzucany i odczyt jest powtarzany. Odczyt, który dwa razy
   trafił na zapis, za trzecim razem wykonuje się z wstrzymanymi zapisami. Liczy się każdy
   zapis, niezależnie od pliku: zapisy są rzadkie i krótkie, a powtórzenie odczytu jest tanie.

Mimo tych zabezpieczeń przed użyciem na ważnych zbiorach warto zrobić kopię zapasową katalogu:
są one sprawdzone testami jednostkowymi z symulowaną awarią, a nie na rzeczywistych urządzeniach,
i nie chronią przed awarią samego nośnika.

## Ręczne wskazanie pozycji na mapie

Przycisk **Set on map** na ekranie przeglądu otwiera pełnoekranową mapę OpenStreetMap (biblioteka
`osmdroid`, bez klucza API):

* dotknięcie mapy stawia pinezkę, a jej współrzędne trafiają do pola **Latitude, longitude**;
* współrzędne można też wpisać lub wkleić ręcznie, w stopniach dziesiętnych, najpierw szerokość
  (`52.2297, 21.0122`, separator: przecinek, średnik lub spacja) – pinezka i mapa przechodzą wtedy
  w to miejsce. Pole jest jedynym źródłem prawdy: zapisywane jest dokładnie to, co w nim widać.
  Pozycja `0, 0` jest odrzucana, bo w całej aplikacji oznacza brak pozycji;
* **Use this location** zapisuje pozycję do pliku i przechodzi do następnego, **Cancel** albo
  systemowe „wstecz” wraca do przeglądu bez zmian;
* mapa otwiera się w miejscu wybranej propozycji, a gdy plik nie ma propozycji – tam, gdzie
  ostatnio wskazano pozycję ręcznie; bez żadnej podpowiedzi pokazuje cały świat;
* plik z ręcznie ustawioną pozycją staje się od razu źródłem propozycji dla kolejnych plików,
  więc po oznaczeniu jednego zdjęcia z serii pozostałe dostają je jako propozycję do **Match**.

Bez połączenia z internetem mapa pozostaje pusta, ale współrzędne nadal można wpisać.

## Dostęp do sieci

Zdjęcia, filmy ani ich metadane nie są nigdzie wysyłane – kod aplikacji nie ma żadnych wywołań
sieciowych poza mapą. Aplikacja ma uprawnienie `INTERNET` z dwóch powodów:

* **Mapa** – pobierane są wyłącznie kafelki mapy z serwerów OpenStreetMap, co ujawnia tym
  serwerom oglądany obszar. Kafelki są trzymane w katalogu podręcznym aplikacji. To jedyne
  miejsce, w którym aplikacja ma korzystać z sieci.
* **Statystyki użycia MediaPipe (wyłączone)** – biblioteka MediaPipe (`tasks-core`), na której
  działa silnik semantyczny, sama dokłada uprawnienia `INTERNET` i `ACCESS_NETWORK_STATE`
  i domyślnie wysyła do Google statystyki użycia: nazwę pakietu i wersję aplikacji, wersję
  MediaPipe, nazwę zadania, czasy działania, liczbę wywołań i kody błędów, a warstwa transportowa
  (`datatransport`) dołącza dane urządzenia (model, producent, wersja systemu, język, kraj,
  operator, rodzaj sieci). Obrazów ani wyników porównania w tych danych nie ma.

  Aplikacja to wyłącza: `AndroidManifest.xml` usuwa rejestrację backendu `cct`, który te dane
  wysyła (`tools:node="remove"` w usłudze `TransportBackendDiscovery`). Bez niej biblioteka
  odrzuca każde zdarzenie, zanim je zapisze lub zaplanuje wysyłkę – w logcat widać wtedy
  ostrzeżenie `Transport backend 'cct' is not registered` – i kasuje paczki zapisane przez
  wcześniejsze wersje aplikacji. Po podniesieniu wersji MediaPipe trzeba sprawdzić, że w scalonym
  manifeście nadal nie ma wpisu `CctBackendFactory`:

  ```bash
  aapt2 dump xmltree app/build/outputs/apk/debug/app-debug.apk --file AndroidManifest.xml | grep -i cct
  ```
* **Dodatki LiteRT (pominięte)** – MediaPipe 1.x działa na środowisku LiteRT. Silnikowi wystarcza
  jego biblioteka natywna; interfejs Javy LiteRT (`litert-api`) jest wykluczony w
  `app/build.gradle.kts`, bo dołożyłby pobieranie modeli przez Google Play („AI delivery"),
  WorkManager i cztery uprawnienia (usługa pierwszoplanowa, blokada wybudzenia, start po
  uruchomieniu telefonu). Po podniesieniu wersji MediaPipe trzeba sprawdzić także listę uprawnień:

  ```bash
  aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | grep uses-permission
  ```

## Testy

Testy jednostkowe Geo (dopasowanie nazw, wybór propozycji, przechodzenie drzewa podkatalogów,
sygnatury i podobieństwo wyglądu na syntetycznych obrazach, parsery, zapis GPS do MP4, zapis GPS
do EXIF prawdziwą biblioteką `exifinterface` na plikach JPEG i PNG z
`app/src/test/resources/exif/`, zabezpieczony zapis z symulacją awarii w połowie, uszkodzoną
albo brakującą kopią oryginału, uszkodzoną nową wersją, utraconą pieczęcią, podmienionym
plikiem, nieczytelnym opisem i katalogiem kopii, kwarantanną i cofaniem, odczyt w trakcie zapisu,
anulowanie skanowania, układ podglądów, liczniki przeglądu, tekst podglądu zapisu) uruchamiają
się razem z pozostałymi:

```bash
./gradlew testDebugUnitTest
```
