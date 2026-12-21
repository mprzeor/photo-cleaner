# Timeline

Funkcja **Timeline** aplikacji PhotoCleaner – do połączenia aplikacji była osobnym projektem
Photo Timeline. Kod: `app/src/main/java/pl/przeor/photocleaner/timeline/`, testy:
`app/src/test/java/pl/przeor/photocleaner/timeline/`. Budowanie i wersje bibliotek opisuje
[README](../README.md).

Interfejs jest po angielsku. Funkcja:

1. pozwala wskazać katalog (Storage Access Framework, bez uprawnień do całej pamięci),
2. skanuje go rekurencyjnie w poszukiwaniu zdjęć i filmów,
3. odczytuje datę wykonania z metadanych (EXIF `DateTimeOriginal` dla zdjęć, atom `mvhd` dla MP4/MOV/3GP, w ostateczności `MediaMetadataRetriever`),
4. układa pliki na osi czasu pogrupowanej po miesiącach i dniach,
5. pozwala przytrzymać miniaturę i przeciągnąć ją na inny dzień lub między inne pliki,
6. przed zapisem pyta o potwierdzenie, pokazując starą i nową datę,
7. pliki bez daty w metadanych oznacza czerwoną ramką (na osi stoją wtedy wg daty z nazwy pliku albo daty modyfikacji),
8. pliki spoza Samsunga Galaxy oznacza niebieską ramką. Producenta zdjęć czyta z EXIF `Make`/`Model`, a filmów z kluczy `com.android.manufacturer`/`com.android.model`, znaczników iTunes `©mak`/`©mod` (stare iPhone'y), atomu Samsung Camera `smta` (model w `mdln`) i pola `auth` („Galaxy S23 Ultra”). Same dane SEF (`sefd`/końcówka `SEFT`) nie wystarczają – dopisuje je też edytor Galerii Samsung do cudzych filmów. Brak producenta = niebieska ramka; okno szczegółów wyjaśnia, skąd wynik,
9. po kliknięciu miniatury pokazuje szczegóły: większy podgląd, datę wykonania, strefę czasową i jej źródło, aparat, nazwę i rozmiar pliku oraz przycisk „Otwórz”.

## Jak działa przeciąganie

- Upuszczenie **na nagłówek dnia** – plik dostaje ten dzień i zachowuje dotychczasową godzinę.
- Upuszczenie **na nagłówek miesiąca** – ten sam dzień miesiąca (przycięty do długości miesiąca) i godzina.
- Upuszczenie **na lewą/prawą połowę innej miniatury** – 1 sekundę przed / po tym pliku.
- Upuszczenie w pustym miejscu na końcu wiersza – tuż po ostatnim pliku w tym wierszu.
- Upuszczenie, które daje tę samą sekundę w tym samym przesunięciu strefy, niczego nie zmienia i aplikacja to mówi. Ta sama sekunda w innym przesunięciu jest zmianą: oś jest sortowana wg czasu lokalnego, więc plik upuszczony obok pliku z innej strefy, od którego dzieli go akurat sekunda, przenosi się obok niego (wcześniej aplikacja odpowiadała, że data jest ta sama, i nic nie robiła).
- Przy krawędzi ekranu lista przewija się sama.
- Plik z czerwoną ramką przytrzymany i puszczony w miejscu (bez celu upuszczenia) dostaje propozycję daty z nazwy pliku (`IMG_20240501_120000.jpg` → 1 maja 2024, 12:00:00), odczytanej jako czas lokalny w strefie najbliższego pliku na osi, który ma własną strefę. Sąsiad jest szukany w całym folderze, także gdy włączony jest filtr „tylko bez daty” – wśród samych plików bez daty nie ma od kogo pożyczyć strefy. Gdy nazwa nie zawiera daty, pojawia się komunikat.
- W dialogu potwierdzenia dwa suwaki pozwalają jeszcze poprawić godzinę i minuty nowej daty (sekundy zostają).
- Suwak szybkiego przewijania pojawia się przy prawej krawędzi w trakcie przewijania; można go złapać i przeciągnąć, a dymek pokazuje dzień pod kciukiem.

## Strefa czasowa

Każdy plik jest pokazywany i sortowany wg swojego czasu lokalnego: z EXIF `OffsetTimeOriginal` (0x9011; zapasowo `OffsetTimeDigitized` 0x9012 i `OffsetTime` 0x9010, format `+02:00`) dla zdjęć, a dla filmów z przesunięcia w tekstowej dacie QuickTime (`com.apple.quicktime.creationdate` lub `©day`, np. `+0200`) albo z klucza Samsunga `samsung.android.utc_offset` (np. `+0100`), który filmy z Galaxy mają obok czasu UTC w `mvhd`.

Gdy plik nie ma własnej strefy (`model/ZoneResolver`):

- zdjęcie bez `OffsetTime*` zostaje w strefie urządzenia – jego czas EXIF jest czasem lokalnym, więc tak wyświetla się bez przesunięcia;
- film bez tekstowej daty i bez klucza `samsung.android.utc_offset` ma w `mvhd` sam czas UTC, więc pożycza strefę najbliższego czasowo zdjęcia (lub filmu ze strefą) zrobionego w ciągu 7 dni; bez takiego sąsiada używa strefy urządzenia;
- pliki bez daty w metadanych są w strefie urządzenia.

Dzięki temu film z Dubaju upuszczony obok zdjęcia z `+04:00` po zapisie wyświetla się obok niego, a nie 3 godziny wcześniej w strefie telefonu.

Przy zmianie daty strefa jest dobierana tak:

| Upuszczenie | Strefa nowej daty |
| --- | --- |
| obok innego pliku (kopiowanie jego daty) | strefa, w której wyświetlany jest sąsiad |
| na nagłówek dnia / miesiąca | strefa, w której wyświetlany jest przeciągany plik |
| film bez własnej strefy (dowolne upuszczenie) | strefa, jaką film pożyczy od zdjęć wokół nowego miejsca – liczona z góry, żeby po zapisie stał tam, gdzie go upuszczono |
| data z nazwy pliku (przytrzymanie pliku bez daty) | strefa najbliższego czasowo zdjęcia (lub filmu ze strefą) w ciągu 7 dni od miejsca, w którym plik stoi na osi – ta sama reguła co dla filmu bez własnej strefy; bez takiego sąsiada strefa urządzenia |
| w pozostałych przypadkach | strefa urządzenia |

Dialog pokazuje, która strefa i skąd zostanie zapisana. Do JPEG trafia ona w `OffsetTimeOriginal`, `OffsetTimeDigitized` i `OffsetTime`; do MP4/MOV w tekstowej dacie QuickTime i w kluczu `samsung.android.utc_offset`, jeśli plik go ma (nadpisywany w tym samym formacie, `+0100` lub `+01:00`; sam `mvhd` jest zawsze w UTC).

Film bez własnej strefy pożycza ją w chwili, która zostanie zapisana – a ta chwila zależy od strefy. Strefa wybrana dla pierwszego przybliżenia (ta sama godzina w nowym dniu) może już nie być najbliższa po przeliczeniu godziny, a film pokazałby się wtedy o innej godzinie albo w innym dniu, niż zapowiadał podgląd. Dlatego aplikacja szuka pary „chwila i strefa”, która zgadza się sama ze sobą (`settleBorrowedZone` w `ui/DropLogic`), i robi to od nowa po każdym ruchu suwaków godziny i minut w dialogu. Gdy takiej pary nie ma – wybrana godzina wypada między zdjęciami z dwóch stref, z których każda „oddaje” film drugiej – dialog pokazuje godzinę i strefę, w jakich film rzeczywiście się wyświetli, i wyjaśnia, dlaczego różni się ona od ustawionej.

Tekstowa data filmu jest przepisywana w takiej postaci i długości, jaką ma w pliku: z przesunięciem `+0200` albo `+02:00`, z ułamkiem sekundy albo bez. Data zapisana w UTC (`…Z`) nie ma miejsca na inne przesunięcie, więc zostaje w UTC, a data w postaci, której aplikacja nie zna, zostaje nietknięta. W obu przypadkach chwila jest zapisana poprawnie (w `mvhd`), ale plik nadal podaje starą strefę – komunikat po zapisie mówi wtedy, że strefa nie została zapisana. Tekst, który nie jest datą, nigdy nie jest nadpisywany. Każdą postać, którą zapis zachowuje, aplikacja umie też odczytać (`meta/Parsers`): ułamek sekundy może mieć od 1 do 9 cyfr przy obu zapisach strefy.

## Zapis daty

| Format | Sposób zapisu |
| --- | --- |
| JPEG | nadpisanie w miejscu istniejących pól EXIF (`DateTimeOriginal`, `DateTimeDigitized`, `DateTime`, `OffsetTime*`; `SubSecTime*` są zerowane) – zmienia się kilkadziesiąt bajtów, reszta pliku zostaje nietknięta. Gdy pól brakuje (zdjęcie bez daty albo bez pola strefy, którą trzeba zapisać), plik jest przepisywany przez ExifInterface – patrz niżej. Strefy telefonu zapisywać nie trzeba – data bez pola strefy jest w niej odczytywana – więc takie zdjęcie jest nadpisywane w miejscu, a komunikat mówi, że strefa nie została zapisana |
| HEIC, HEIF, AVIF | tylko nadpisanie istniejących pól w miejscu (blok EXIF znajdowany przez `meta/iinf/iloc`). Pól nie da się dodać, więc zdjęcia bez daty w metadanych nie można zapisać; gdy brakuje pola strefy, zapisywany jest sam czas lokalny i komunikat o tym informuje |
| PNG, WebP | przepisanie pliku przez ExifInterface |
| MP4, MOV, M4V, 3GP | łatanie w miejscu `creation_time`/`modification_time` w `mvhd`, `tkhd`, `mdhd`; tekstowe daty QuickTime (w postaci, jaką mają w pliku) i klucz `samsung.android.utc_offset` też są nadpisywane |
| DNG, GIF, MKV, WebM, AVI… | tylko odczyt – dialog o tym informuje i blokuje zapis |

### Bezpieczeństwo zapisu

Geo i Timeline zapisują do tych samych plików, więc każdy zapis, każde cofnięcie i naprawa po starcie – w obu funkcjach – odbywa się pod jedną blokadą (`di/MediaWrites`): dwa zapisy nigdy nie biegną naraz.

To, co aplikacja pamięta o pliku między dwoma zapisami – niedokończony zapis, kopia do przywrócenia – jest przypisane do samego pliku, a nie do adresu, przez który został zapisany (`di/DocumentKey`). Plik w wybranym folderze ma adres zależny od tego folderu, więc to samo zdjęcie otwarte przez `DCIM` i przez `DCIM/Camera` ma dwa różne adresy, a Geo i Timeline mają osobne foldery, które można w każdej chwili zmienić.

Zapis w miejscu nie może uszkodzić obrazu ani filmu: nic się nie przesuwa. Przerwany w połowie zostawiłby jednak część pól z nową datą, a część ze starą – na przykład nową godzinę ze starą strefą. Dlatego ma własny dziennik (`meta/PatchJournal`):

1. zanim zmieni się pierwszy bajt, do prywatnego katalogu aplikacji trafia zapis zakresów, które mają się zmienić: co w nich było i co ma być,
2. zakresy są nadpisywane, a wynik odczytywany z powrotem,
3. gdy zapis albo kontrola się nie powiedzie, stare bajty wracają od razu i komunikat błędu jest prawdziwy: plik jest taki jak przedtem,
4. zapis dziennika znika po udanej kontroli albo po wycofaniu.

Jeśli aplikacja zostanie zabita w trakcie albo wycofanie też się nie uda, zapis dziennika zostaje. Przy następnym starcie (i przed kolejnym zapisem do tego pliku) aplikacja patrzy, co jest w zapisanych zakresach: same stare bajty – nic się nie stało; same nowe – zapis jest kompletny i zostaje; jedne i drugie – stare bajty wracają i aplikacja o tym informuje; coś innego – plik zmienił ktoś inny, więc zostaje nietknięty, a aplikacja prosi o sprawdzenie jego daty.

Zapis dziennika, który jest uszkodzony – nie mówi już, co przywrócić ani w którym pliku – nie jest po cichu usuwany: któryś plik mógł przez niego zostać z datą zapisaną w połowie. Aplikacja mówi o tym raz, przy starcie, i prosi o sprawdzenie dat ostatnio zmienianych plików, a to, co z zapisu zostało, odkłada w tym samym katalogu pod nazwą z końcówką `.damaged` (zostaje 20 najnowszych). Odłożony zapis nie wstrzymuje kolejnych zmian.

Same zakresy nie mówią, czy to nadal ten sam plik: inne zdjęcie z tego samego aparatu ma datę w tym samym miejscu, a data złożona z cyfr starej i nowej wyglądałaby jak zapis przerwany w połowie. Dlatego zapis dziennika zawiera też rozmiar pliku i skrót próbki tego, czego zapis nie dotyka (`di/ContentSample`: cały plik, gdy jest mały, a w dużym 64 okna po 4 kB rozłożone od początku do końca, bez zmienianych zakresów). Stare bajty wracają tylko do pliku, który ma ten sam rozmiar i tę samą próbkę; inny zostaje nietknięty, jak plik zmieniony przez kogoś innego. Zapisy dziennika z wcześniejszej wersji aplikacji nie mają tych danych i są oceniane po samych zakresach. Gdy zapisu dziennika nie da się usunąć po rozliczeniu, kolejna zmiana tego pliku jest odrzucana: zostawiony, przy następnym starcie byłby rozliczany jeszcze raz, a nowa data złożona z cyfr jego starej i nowej wyglądałaby dla niego jak zapis przerwany w połowie i zostałaby cofnięta.

Z kilku przerwanych zapisów jednego pliku najpierw oceniany jest najpóźniejszy; gdy nie da się go teraz uporządkować, wcześniejsze czekają na następny start, bo dopóki późniejszy zapis tkwi w pliku w połowie, nie da się ich ocenić. Cofnięcie zmiany jest takim samym zapisem i przechodzi przez ten sam dziennik.

Pole, które już zawiera żądaną wartość, nie jest zapisywane ponownie. Zapis daty identycznej z tą, którą plik już ma, niczego więc nie zmienia i daje się cofnąć – cofnięcie nie ma wtedy nic do zrobienia.

Przepisanie całego pliku (JPEG bez pól, PNG, WebP, dostawcy bez zapisu swobodnego) jest chronione dziennikiem (`io/ReplaceJournal`), bo SAF nie umie podmienić pliku atomowo:

1. nowa wersja powstaje na prywatnej kopii i jest sprawdzana (data odczytuje się poprawnie, obraz dekoduje się do tych samych wymiarów); kopia jest czytana przez otwarcie pliku do odczytu i zapisu (`io/ExactRead`) – od Androida 12 otwarcie tylko do odczytu może zwrócić zdjęcie z wyzerowaną pozycją GPS, a ta po przepisaniu pliku przepadłaby na stałe. Dla pamięci telefonu (dostawcy `externalstorage`, `media` i `downloads` oraz adresy MediaStore) nie ma więc zapasowego otwarcia tylko do odczytu: gdy odczytu i zapisu nie da się w danej chwili uzyskać, plik nie jest czytany, a więc i nie jest zapisywany. Tylko do odczytu czytany jest wyłącznie plik dostawcy, który nie oferuje nic innego (chmura). Kopia musi mieć dokładnie tyle bajtów, ile ma plik (albo ile podaje dostawca, gdy plik jest strumieniowany), a dostawca nie może zgłosić błędu w trakcie – inaczej zapis jest odrzucany. Chmurowy dostawca, który urwie strumień w połowie, daje zwykły koniec danych, a ucięte zdjęcie trafiłoby i do pliku, i do kopii do cofnięcia. Gdy rozmiaru nie podaje ani plik, ani dostawca, zapis jest odrzucany od razu: nie ma wtedy jak stwierdzić, że odczytano całość, a drugi odczyt niczego nie dowodzi – dostawca, który ma pod ręką tylko początek pliku, poda ten sam początek dwa razy. Adres pliku innego użytkownika albo profilu telefonu (`10@com.android.externalstorage.documents`) jest traktowany jak adres tego samego dostawcy,
2. gotowa kopia trafia do prywatnego katalogu aplikacji (nie do cache, który system może wyczyścić) i od razu liczony jest jej skrót SHA-256 – przed ostatnim spojrzeniem na plik, a nie po nim: liczenie skrótu dużego pliku trwa, a między tym spojrzeniem a zapisem nie powinno stać nic powolnego,
3. tuż przed zapisem aplikacja czyta plik jeszcze raz i sprawdza, czy nadal zawiera to, z czego powstała nowa wersja (ten sam skrót). Przygotowanie dużego pliku trwa, a blokada aplikacji nie zatrzymuje innych programów; gdy plik w tym czasie się zmienił, nic nie jest zapisywane i komunikat prosi o ponowienie,
4. do dziennika trafia wpis z adresem pliku, skrótem kopii, skrótem tego, co zapis zastał w pliku, i własną sumą kontrolną,
5. dopiero wtedy oryginał jest nadpisywany, a po zapisie odczytywany w całości i porównywany bajt po bajcie – rozmiar pliku musi być znany i taki sam jak rozmiar nowej wersji, a odczyt musi dojść do końca, bo strumień urwany dokładnie tam, gdzie kończy się nowa wersja, niczego nie dowodzi, gdy plik ciągnie się dalej (zwykły plik jest przedtem przycinany do nowej długości i zrzucany na nośnik; dostawca bez zapisu swobodnego daje strumień, którego nie da się ani przyciąć, ani zrzucić – tam o wyniku mówi samo porównanie). Plik bez zapisu swobodnego jest otwierany tylko w trybach, które go najpierw obcinają (`rwt`, `wt`). Zwykłego `w` aplikacja nie używa: dostawca może w nim pisać po starej zawartości bez obcinania, a mieszanki nowego początku ze starym końcem nie dałoby się potem rozpoznać. Druga próba po nieudanym nadpisaniu też jest robiona tylko wtedy, gdy plik zawiera to, co zapis zastał albo zdążył zostawić,
6. wpis znika po udanym porównaniu.

Dopóki wpisu nie ma w dzienniku (krok 4), do pliku nic nie jest zapisywane. Gdy coś zawiedzie wcześniej – plik zmienił się w trakcie przygotowań, wpisu nie da się zapisać – nowa wersja wraca tam, skąd przyszła, zamiast zniknąć. Ma to znaczenie przy cofaniu: tam „nową wersją” jest jedyna kopia oryginału, więc cofnięcie odrzucone na tym etapie można ponowić.

Dostawca, który tuż po zapisie podaje jeszcze stary rozmiar pliku, nie przejdzie porównania z kroku 5, choć zapis się udał. Zapis jest wtedy zgłaszany jako przerwany, wpis zostaje, a przy następnym starcie aplikacja rozpoznaje w pliku całą nową wersję i zamyka sprawę.

Jeśli aplikacja zostanie zabita w kroku 4, przy następnym uruchomieniu zapis jest dokańczany z zachowanej kopii – od razu przy starcie, zanim otworzy się którakolwiek funkcja (`di/StartupRecovery`) i zanim folder zostanie przeskanowany. To samo dzieje się, gdy nadpisanie nie uda się dwa razy z rzędu: wpis zostaje, a zaległe wpisy jednego pliku są dokańczane w kolejności powstania. Gdy wcześniejszego nie da się dokończyć, późniejszy zapis tego samego pliku czeka na następny start: dokończony teraz zostałby potem nadpisany przez wcześniejszy.

Wpis pojawia się w dzienniku dopiero wtedy, gdy jest kompletny. Jeśli mimo to jego suma kontrolna się nie zgadza albo kopia ma inną długość lub inny skrót niż zapisane we wpisie (także wtedy, gdy długość jest ta sama, a zmieniła się zawartość), został uszkodzony później – a plik docelowy mógł zostać ucięty przez zapis, którego wpis dotyczy. Takiej kopii aplikacja nie zapisuje do żadnego pliku, ale też jej nie kasuje: odkłada ją tam, gdzie użytkownik ją znajdzie (`di/RecoveredFiles`, patrz niżej), i mówi o tym (gdy nazwy pliku nie da się odczytać, kopia nazywa się `unfinished-save-…`). Gdy nie ma jej gdzie przenieść, zostaje do następnego startu. Wpisy zapisane przez wcześniejszą wersję aplikacji nie mają sumy ani skrótów i są dokańczane jak dotąd.

Wpis, którego w danej chwili nie da się odczytać (błąd odczytu), nie jest przez to uszkodzony. Zostaje nietknięty, późniejsze zapisy czekają razem z nim na następny start, a dopóki się nie odczyta, żaden nowy zapis – daty ani pozycji – nie jest wykonywany, bo taki wpis może dotyczyć każdego pliku. Tak samo działa dziennik zapisów w miejscu: zapis nieczytelny w danej chwili zostaje, a wcześniejsze czekają.

To samo dotyczy całego katalogu dziennika. Gdy nie da się go wylistować, nie wiadomo, co w nim jest, więc aplikacja nie uznaje go za pusty: naprawa po starcie niczego nie rusza i niczego nie sprząta, a każdy nowy zapis jest odrzucany z komunikatem, dopóki katalog znów się nie odczyta. Naprawa po starcie patrzy do katalogu raz i z tego jednego spojrzenia korzysta i przy szukaniu zaległych zapisów, i przy sprzątaniu po nich – inaczej lista odczytana za drugim razem jako pusta pozwoliłaby skasować kopie znalezione chwilę wcześniej.

Zanim zaległy zapis zostanie dokończony, aplikacja sprawdza, czy plik jest nadal tym, do którego zapis był robiony. Musi zawierać to, co zapis w nim zastał (ten sam skrót SHA-256), albo początek nowej zawartości – tyle, ile zdążyło się zapisać, w tym całość. Plik musi być przy tym odczytany w całości: gdy dostawca urwie strumień albo odda pusty, to, co udało się odczytać, niczego nie dowodzi – początek pliku pasowałby do każdego zdjęcia z tego samego aparatu – i zapis czeka na następną próbę. Jeśli plik zawiera coś innego, pod tym adresem leży już inny plik, na przykład inne zdjęcie skopiowane pod tę samą nazwę. Taki plik zostaje nietknięty, kopia z zapisu jest odkładana (`di/RecoveredFiles`), a aplikacja o tym informuje. Gdy wychodzi to przed kolejnym zapisem do tego pliku, ten zapis jest odrzucany z komunikatem, a następna próba nie ma już nic na przeszkodzie. Z kilku zaległych zapisów jednego pliku wystarczy, że plik rozpozna którykolwiek: każdy zaczynał od tego, co zostawił poprzedni. Dlatego wpisy dokończonych zapisów znikają dopiero wtedy, gdy uporządkowane są wszystkie zapisy tego pliku: gdyby naprawa została przerwana między dwoma, późniejszy zapis rozpozna plik po zawartości wcześniejszego.

Dopóki taki wpis istnieje, plik może być niekompletny, a wpis zostałby później nałożony na to, co plik będzie wtedy zawierał. Dlatego każdy kolejny zapis do tego pliku – zmiana daty, cofnięcie, a także zapis pozycji i cofnięcie w Geo – najpierw porządkuje to, co zostało niedokończone: dokańcza zaległy zapis całego pliku, wycofuje przerwany zapis w miejscu i przywraca plik po zapisie pozycji w Geo, którego nie udało się ani dokończyć, ani wycofać (`PendingWrites.finish`). Kopia oryginału czeka wtedy w Geo i przy następnym starcie zostałaby nałożona na nową datę. Zaległości są znajdowane niezależnie od tego, przez który wybrany folder plik jest teraz otwierany. Jeśli porządkowanie się nie uda, nowy zapis nie jest wykonywany i komunikat o tym informuje. Gdy pliku docelowego już nie ma, kopia jest odkładana – ale tylko wtedy, gdy wiadomo, że go nie ma (`SafOps.isGone`, reguły w `io/Presence`). Dla pamięci telefonu i karty SD wystarczy, że sam plik nie odpowiada, a wybrany folder, przez który był otwierany, odpowiada: ci dostawcy patrzą wprost do systemu plików. Odpowiedź folderu jest jedynym znakiem, że dostawca w ogóle mógł sprawdzić: jego chwilowa awaria wygląda tak samo jak wyjęta karta, a to, że nośnik jest zamontowany, tych dwóch przypadków nie rozróżnia. Dlatego plik, którego cały wybrany folder został usunięty, też nie jest uznawany za usunięty – wpis i kopia czekają, a aplikacja przypomina o nich przy każdym starcie. Dostawca chmurowy musi wprost odpowiedzieć, że takiego dokumentu nie ma, i jednocześnie pokazać folder; brak odpowiedzi, odpowiedź „jeszcze ładuję” albo błąd znaczą tylko „nie wiadomo” – folder mógł zostać podany z pamięci, gdy telefon jest offline. Plik, którego nie da się otworzyć, bo karta SD jest wyjęta albo dostawca jest niedostępny, nie jest uznawany za usunięty: wpis i kopia czekają bez ograniczenia czasu, a zapis jest ponawiany przy każdym starcie. Z tego samego powodu zapis dziennika zapisów w miejscu jest usuwany tylko wtedy, gdy pliku na pewno nie ma.

Odłożona kopia może być jedyną całą, więc trafia tam, gdzie właściciel ją znajdzie i gdzie przetrwa odinstalowanie aplikacji (`di/RecoveredFiles`). Od Androida 10 jest to pamięć współdzielona: `Pictures/PhotoCleaner recovered` dla zdjęcia, `Movies/PhotoCleaner recovered` dla filmu i `Download/PhotoCleaner recovered` dla wszystkiego innego (plik RAW, kopia bez nazwy). Kopia jest tam dodawana przez MediaStore, do czego nie trzeba uprawnień, widać ją w Galerii i w każdym menedżerze plików, a liczy się dopiero wtedy, gdy odczytuje się z powrotem z tym samym skrótem co kopia w aplikacji i gdy MediaStore potwierdzi, że przestała być ukryta (zmiana stanu „w przygotowaniu” może nie objąć żadnego wiersza, nie zgłaszając błędu; kopia, która w nim zostaje, nie jest nikomu pokazywana i po pewnym czasie znika). Własny katalog aplikacji `Android/data/pl.przeor.photocleaner/files/recovered` jest używany na Androidzie 9 i starszych oraz w ostateczności, gdy MediaStore odmówi; od Androida 11 inne aplikacje do niego nie zajrzą i znika on razem z aplikacją. Dlatego kopia, która od Androida 10 musiała tam trafić, nie zostaje tam na stałe: przy każdym starcie aplikacja próbuje jeszcze raz przenieść ją do pamięci współdzielonej (`RecoveredFiles.publishWaiting`), a ekran startowy pokazuje, ile takich kopii czeka, i pozwala zapisać je do wybranego folderu (`RecoveredFiles.exportTo`). Kopia znika z katalogu aplikacji dopiero wtedy, gdy w nowym miejscu odczytuje się z tym samym skrótem. Kopia zapisana do wybranego folderu jest przy tym czytana tak, jak leży w pamięci (`SafOps.digestOfStream`, te same tryby otwarcia co przy porównaniu po zapisie daty): zwykły odczyt z pamięci telefonu może oddać zdjęcie z wyciętą pozycją GPS, a wtedy skrót nigdy by się nie zgodził i dopiero co zapisana kopia byłaby kasowana. Ten katalog jest wyłączony z kopii zapasowej Androida i z przenoszenia na inne urządzenie (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`) – tak jak kopie bezpieczeństwa, z których pochodzi to, co do niego trafia.

### Cofanie zmiany daty

Ostatnią zmianę daty można cofnąć przyciskiem „Undo” w komunikacie po zapisie albo pozycją „Undo date change” w menu. Cofnięcie przywraca plik bajt w bajt, a nie „wpisuje starą datę”, więc wracają też sekundy ułamkowe, pola strefy i wszystko inne, co zapis zmienił.

- Zapis w miejscu (MP4, JPEG, HEIC) zwraca listę nadpisanych zakresów ze starą i nową zawartością (`meta/BytePatch`). W filmie zakresem jest całe pole – oba czasy nagłówka, cała tekstowa data, całe przesunięcie – także wtedy, gdy zmienił się w nim jeden bajt (zmiana o sekundę); dzięki temu cofnięcie zauważa, że resztę pola ktoś w międzyczasie zmienił, i jest wtedy odrzucane. Cofnięcie wpisuje starą zawartość z powrotem – przez ten sam dziennik co zapis, więc cofnięcie przerwane w połowie zostawia plik takim, jaki był przed cofnięciem.
- Przepisanie całego pliku zachowuje prywatną kopię oryginału, jej skrót SHA-256 i skrót tego, co trafiło do pliku. Cofnięcie podmienia plik na kopię przez ten sam dziennik co zapis – ale najpierw sprawdza, czy kopia nadal ma ten sam skrót. Kopia leży w pamięci aplikacji od chwili zapisu; ucięta albo zmieniona zostałaby zapisana na dobry plik i odczytana jako udane cofnięcie. Uszkodzona kopia oznacza więc odmowę i plik zostaje taki, jaki jest.
- Przed cofnięciem aplikacja sprawdza, czy plik nadal zawiera to, co zostawił zapis (te same bajty w nadpisanych zakresach albo ten sam skrót). Jeśli coś go w międzyczasie zmieniło, cofnięcie jest odrzucane i plik zostaje nietknięty. Czym innym jest plik, którego nadpisane zakresy mają już w całości starą zawartość: tak zostawia go cofnięcie, które zapisało ostatni bajt, ale zostało przerwane, zanim wynik dało się sprawdzić (dziennik uznaje taki zapis za kompletny i go zostawia). Ponowione cofnięcie nie ma wtedy nic do zapisania i kończy się powodzeniem, zamiast zgłaszać, że plik został zmieniony.
- W filmie nadpisane zakresy muszą też nadal leżeć w nagłówku `moov`. Zapis, który nie ma miejsca na powiększenie nagłówka (pozycja GPS dodana w Geo), dopisuje nowy nagłówek na końcu pliku, a stary zamienia w atom `free`. Stare bajty wyglądają wtedy na nietknięte, ale nikt ich już nie czyta, więc takie cofnięcie też jest odrzucane.
- Gdy po udanym zapisie albo cofnięciu pliku nie da się od razu odczytać ponownie – także wtedy, gdy widać go na liście, ale nie da się go otworzyć – aplikacja nie zgłasza błędu i nie pokazuje pliku jako „bez daty”: pokazuje go z datą, która została zapisana (albo takim, jaki był przed zmianą), a cofnięcie pozostaje dostępne.
- Wraca też poprzednia data modyfikacji pliku, o ile aplikacja ma „Dostęp do wszystkich plików”.

- Cofnięcie, które nie powiodło się, zanim cokolwiek zostało zapisane – karta SD chwilowo niedostępna, nieczytelny w tej chwili wpis dziennika – pozostaje dostępne i można je ponowić; kopia oryginału nie jest wtedy kasowana. Przepada tylko wtedy, gdy plik został zmieniony, kopia okazała się uszkodzona albo została już przekazana dziennikowi, który sam dokończy cofnięcie.
- Data pokazana na podstawie zapisu, bez ponownego odczytu pliku (dwa punkty wyżej), nie trafia do pamięci skanowania: następny skan czyta plik od nowa. Strefa jest przy tym pokazywana tylko wtedy, gdy plik po zapisie sam ją podaje. Film, który nie podaje żadnej strefy, po zapisie nadal jej nie podaje (nie ma na nią pola), więc dalej pożycza strefę od plików wokół, zamiast użyczać im strefy, której nie ma w żadnym pliku.
- Dopóki trwa zapis daty albo cofnięcie, pozycja menu „Change folder” jest nieaktywna, a folder wybrany mimo to (okno wyboru było już otwarte) nie jest przyjmowany – aplikacja prosi o ponowny wybór. Zmiana folderu porzuca oczekujące cofnięcie razem z kopią oryginału, a trwające cofnięcie właśnie tę kopię czyta.

Pamiętana jest tylko ostatnia zmiana. Przepada po kolejnej zmianie daty, po wybraniu innego folderu i po zamknięciu aplikacji.

Daty sprzed 1980 r. nie da się zapisać: czytniki metadanych odrzucają wcześniejsze lata jako niewiarygodne, więc plik po takim zapisie byłby pokazywany jako „bez daty”, choć zapis by się udał. Aplikacja odmawia przed zapisem; liczy się rok zarówno w wybranej strefie, jak i w UTC.

## Data modyfikacji pliku (Galeria Samsung)

Galeria Samsung datuje filmy według daty modyfikacji pliku, nie według metadanych MP4, więc film ze zmienioną datą pokazywałby się tam pod datą edycji. Przez wybierak katalogów (SAF) nie da się ustawić daty pliku, dlatego aplikacja robi to zwykłą ścieżką (`io/FileTimes`) – wymaga to uprawnienia „Dostęp do wszystkich plików” (Android 11+; na starszych `WRITE_EXTERNAL_STORAGE`). Gdy jest nadane, po każdym zapisie data modyfikacji pliku jest ustawiana na nową datę wykonania i plik jest ponownie indeksowany przez skaner mediów. Dialog potwierdzenia pokazuje stan tego uprawnienia i przycisk do jego nadania; jest też w menu.

Ustawienie daty pliku odbywa się po zapisie daty w metadanych i nigdy nie zamienia udanego zapisu w błąd. Gdy się nie powiedzie – brak uprawnienia, albo data sprzed 1970 r., której plik mieć nie może – komunikat mówi, że data została zapisana, a data pliku nie, i cofnięcie pozostaje dostępne. Bez uprawnienia data modyfikacji nie zostaje „po staremu”: sam zapis ustawia ją na dzisiejszą, więc komunikat mówi, że nie dało się jej ustawić na nową datę wykonania.

## Pamięć skanowania

Samo wylistowanie katalogu jest szybkie. Czas zabiera otwieranie i parsowanie każdego pliku, dlatego wyniki są zapamiętywane (`scan/ScanCache`):

- Dla każdego wybranego folderu aplikacja trzyma listę plików z odczytanymi metadanymi: datą wykonania, strefą i danymi aparatu.
- Przy starcie zapamiętana lista pojawia się od razu, a w tle folder jest listowany od nowa. Czytane są tylko pliki nowe oraz te, którym zmienił się rozmiar albo data modyfikacji. Usunięte znikają z listy.
- Podfolder, którego nie udało się wylistować (brak dostępu, dysk w chmurze, który nie wczytał się na czas), jest pomijany. Nad osią stoi wtedy informacja, ile takich podfolderów było, i zostaje tak długo, jak ta lista jest na ekranie. Pliki z pominiętego podfolderu znikają z osi i z pamięci, więc następny udany skan czyta je od nowa: pokazywanie ich z pamięci zachęcałoby do zapisania daty w pliku, którego nikt nie potwierdził. Jeśli nie da się wylistować samego wybranego folderu, skan kończy się błędem, a lista i pamięć zostają takie, jakie były.
- Okno potwierdzenia zmiany daty otwarte na pliku z zapamiętanej listy jest zamykane z komunikatem, gdy skan potem tego pliku nie znalazł albo odczytał z niego co innego, niż okno pokazuje: inną datę, inną strefę albo nie zdołał go tym razem odczytać (`UiState.staleIn`). Inaczej potwierdzenie nadpisałoby datę, której nikt nie widział – plik mógł zostać zmieniony przez inny program od czasu, gdy został zapamiętany. To samo jest sprawdzane jeszcze raz w chwili potwierdzenia: data jest zapisywana tylko w pliku, który jest na aktualnej liście i wygląda tak, jak pokazuje okno. Sam rozmiar i data modyfikacji okna nie zamykają. Zapis, który już trwa, kończy się normalnie.
- Przycisk odświeżania działa tak samo. Pozycja menu „Read all files again” pomija pamięć i czyta wszystko od zera, na wypadek gdyby inny program zmienił plik bez ruszania jego rozmiaru i daty modyfikacji.
- Po zmianie daty i po cofnięciu pamięć jest od razu aktualizowana.
- Plik, którego w czasie skanu nie dało się otworzyć (nośnik chwilowo niedostępny, zajęty dostawca) albo którego odczyt urwał się po otwarciu, jest pokazywany jak plik bez daty, ale do pamięci nie trafia, więc następny skan czyta go ponownie. W filmie błąd nośnika jest odróżniany od nagłówka, którego parser nie rozumie (`meta/ReadWatch`): tylko pierwszy znaczy „nie odczytano”. Film, którego nie zdołał otworzyć ani parser nagłówka, ani systemowy czytnik, też liczy się jako nieodczytany: „bez daty” jest dopiero film, który przynajmniej jeden z nich przeczytał. Zapamiętany jako „bez daty” zostałby taki do czasu zmiany samego pliku. Plik, który się otwiera, ale daty nie podaje, jest zapamiętywany normalnie.
- Taki nieodczytany plik wygląda jak plik bez daty, ale może ją mieć. Dlatego tuż przed zapisem daty aplikacja czyta go jeszcze raz (`DateWriter.refusalOfAnUnreadFile`). Zapis idzie dalej tylko wtedy, gdy plik się odczytuje i daty rzeczywiście nie ma. Jeśli ją ma, nic nie jest zapisywane – inaczej prawdziwa data zostałaby zastąpiona, zanim ktokolwiek ją zobaczył – a plik od razu pokazuje się na osi z tą datą. Jeśli nadal nie da się go odczytać, zapis też jest odrzucany. Nie dotyczy to pliku, do którego aplikacja sama przed chwilą zapisała datę i nie zdołała go ponownie odczytać: tę datę użytkownik widzi.
- Pamięć jest związana z zainstalowaną wersją aplikacji: po instalacji nowego APK pierwszy start czyta wszystko od nowa, bo nowa wersja może inaczej interpretować metadane.
- Pamięć zna strefę czasową, w której było urządzenie, gdy pliki były czytane. Data bez własnej strefy (EXIF większości aparatów: sama „10:00”) jest czytana jako czas lokalny urządzenia, więc po zmianie strefy telefonu oznacza inną chwilę. Takie pliki są wtedy czytane od nowa; daty z własną strefą zostają z pamięci. Filmy bez własnej strefy też są czytane ponownie, choć ich czas w `mvhd` jest w UTC – z samej pamięci nie da się tego odróżnić.
- Plik pamięci ma sumę kontrolną i jest podmieniany w całości. Uszkodzony albo niepełny jest ignorowany i kasowany. Trzymane są dane 12 ostatnio używanych folderów w prywatnym katalogu aplikacji (`no_backup/scan-cache`).

## Struktura

Ścieżki poniżej są względem pakietu `pl.przeor.photocleaner.timeline`.

- `scan/FolderScanner` – rekurencyjny skan przez `DocumentsContract`, równoległy odczyt metadanych. Drzewo przechodzi ten sam kod co w Geo (`geo/io/TreeWalker`, `geo/scan/inParallel`): katalog albo plik, który dostawca pokazuje w dwóch miejscach, liczy się raz, a skan anulowany (wybrano inny folder) nie zgłasza już postępu. Folder, który dostawca dopiero wczytuje (dysk w chmurze odpowiada wtedy częścią listy), jest odpytywany ponownie, aż lista będzie kompletna – najwyżej 30 sekund (`di/FolderListing`); lista niepełna albo z błędem dostawcy liczy się jak folder, którego nie da się wylistować, a nie jak folder z mniejszą liczbą plików. Skan zwraca listę plików razem z liczbą podfolderów, których nie wylistował (`FolderScanner.Result`), a ekran pokazuje ją z `UiState.unreadableFolders`. Anulowanie jest sprawdzane przed każdym folderem, przed każdym pytaniem do dostawcy i przed każdym czekaniem. Skan czeka na koniec naprawy po starcie (`di/StartupRecovery`).
- `meta/MetadataReader`, `meta/Mp4DateWriter`, `meta/ExifInPlaceWriter` (z `ExifLocator` i `ExifDateFields`), `meta/ExifDateWriter`, `meta/DateWriter` – odczyt i zapis dat.
- `scan/ScanCache` – pamięć metadanych między uruchomieniami (format pliku, zapis i odczyt, decyzja „plik bez zmian”).
- `meta/BytePatch` – zapamiętane zakresy nadpisane przez zapis w miejscu i ich przywracanie (cofanie).
- `meta/PatchJournal`, `meta/SafePatch` – dziennik zapisu w miejscu: wycofanie zapisu przerwanego w połowie, od razu albo przy następnym starcie; plik jest rozpoznawany po rozmiarze i próbce reszty zawartości.
- `di/ContentSample` (poza pakietem Timeline) – skrót próbki tego, czego zapis w miejscu nie dotyka; używają go Timeline i Geo.
- `PendingWrites` – jedno wejście dla wszystkiego, co chce zapisać do pliku: porządkuje to, co na nim zostało niedokończone – zapisy Timeline (cały plik i w miejscu) oraz zapis pozycji z Geo (`geo/GeoBackups`).
- `di/DocumentKey` (poza pakietem Timeline) – rozpoznaje ten sam plik pod adresami z różnych wybranych folderów.
- `io/ReplaceJournal`, `io/SafeReplace`, `io/ContentDigest` – podmiana całego pliku z dziennikiem i dokańczaniem po przerwaniu, skrót zawartości.
- `io/ExactRead` – tryby otwarcia przy czytaniu pliku bajt w bajt (kopia do przepisania, porównanie po zapisie; bez trybu tylko do odczytu dla pamięci telefonu) i przy jego podmianie (tylko obcinające), kontrola, czy odczytano cały plik, i odmowa, gdy jego rozmiaru nikt nie podaje.
- `io/SafOps` – operacje na dokumentach SAF: kopia do pliku, porównanie zawartości, rozpoznanie, że dokumentu na pewno już nie ma (`isGone`).
- `io/Presence` – reguły tego rozpoznania: co odpowiedź dostawcy mówi o pliku lokalnym, a co o pliku w chmurze.
- `di/RecoveredFiles` (poza pakietem Timeline) – miejsce, do którego Timeline i Geo odkładają kopie, których nie da się już zapisać tam, gdzie należą: `Pictures`, `Movies` albo `Download` → `PhotoCleaner recovered`, a na starszych Androidach własny katalog `recovered`.
- `ui/TimelineGrid` – siatka z nagłówkami, gest „przytrzymaj i przeciągnij”, podgląd celu i nowej daty.
- `ui/DropLogic` – czysta logika wyznaczania celu upuszczenia, nowej daty, strefy dla daty z nazwy pliku i strefy pożyczanej przez film (testowana jednostkowo).
- `ui/ConfirmDateChangeDialog` – potwierdzenie ze starą i nową datą.
