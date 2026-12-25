# Źródła danych autoBus

## Wałbrzych

Domyślnie aplikacja korzysta z [portalu miejskiego](https://rozklad.walbrzych.eu/).
W **Ustawienia → Opcje deweloperskie → API Wałbrzycha** można wybrać tryb automatyczny,
wyłącznie portal lub wyłącznie MyBus. Wybór obowiązuje także widżety i powiadomienia.
W trybie automatycznym błąd pobierania lub parsowania uruchamia próbę MyBus.
Poprawna pusta tablica lub brak pojazdów to prawidłowy wynik.
Portal zawsze używa HTTPS. Przełącznik HTTPS dotyczy połączeń MyBus.

Żądania GET do `https://rozklad.walbrzych.eu/Home/` zwracają JSON lub XML, czasem z typem `text/html`.

| Operacja | Parametry | Zastosowanie |
| --- | --- | --- |
| GetTimetableInformation | — | Aktualna wersja, data obowiązywania i flaga przyszłej wersji |
| GetMapBusStopList | ttId | Współrzędne, przystanki, numery publiczne i linie |
| GetRouteList | ttId | Powiązanie oznaczenia linii z routeId w tej wersji |
| GetTracks | routeId, ttId | Główne warianty, kolejność przystanków i geometria odcinków |
| GetBusStopTimeTable | busStopId, routeId, ttId | Minuty od północy, dni, kierunki i planowe tripId |
| GetTripTimeTable | tripId, ttId | Kolejność i planowe czasy przystanków kursu |
| GetTimetableReal | busStopId | Tablica XML. Pole t zawiera ETA lub godzinę, s to czas względny |
| CNR_GetVehicles | r, d, nb | Pozycje, identyfikatory kursów, stan i odchylenie w sekundach |
| CNR_GetVehicleTimeTable | n | Kierunek i pozostałe przystanki pojazdu |

Dane GPS wymagają sesji portalu. Na ekranie mapy oraz przy sprawdzaniu odchyleń na
otwartej tablicy przystanku aplikacja uruchamia stronę operatora
w WebView, pobiera odpowiedzi przez jej klienta AJAX i parsuje XML w Kotlinie.
Zapytanie o pojedynczy pojazd zawiera linię i numer boczny. Aplikacja odróżnia kurs
aktywny od następnego. Identyfikatory kursów planowych, kursów na żywo i zapytań
MyBus należą do osobnych przestrzeni.

Na ekranie przystanku pierwszeństwo ma prognoza w minutach z `t` portalu lub
z `v` myBus dla kursu z `n != 0`. Dla wpisów godzinowych z numerem bocznym
aplikacja sprawdza pojazdy w tle podczas wyświetlania tablicy. Zapytania do
portalu grupuje według linii, a do myBus wysyła listę numerów bocznych.
Odczyt odchylenia wymaga zgodności linii, numeru bocznego i aktywnego kursu
(`id` z tablicy z polem 5 w CNR lub `i` z `ik` w myBus). Następny kurs nie wystarcza.

W stanach 1 i 2 pole 13 w CNR (`Odchylenie` w kodzie portalu) i atrybut `o`
w myBus podają sekundy. Wartość ujemna oznacza opóźnienie, dodatnia przyspieszenie,
a zero jazdę zgodnie z planem. W innych stanach liczba może oznaczać czas postoju.
Po potwierdzeniu odchylenia aplikacja pokazuje pozostałe pełne minuty, również
powyżej 30 minut. Używa czasu z tablicy, który może już obejmować odchylenie
(`s` w portalu, `t` względem zegara serwera w myBus). Nie dodaje go ponownie.
Samo `s` nie potwierdza prognozy. Przy braku potwierdzenia pozostaje godzina.
Odczyt odchyleń na żądanie nie uruchamia WebView w usługach ani widżetach.

Portal udostępnia godziny oddzielnie dla każdej pary przystanku i linii.
Aplikacja pobiera katalog i przebiegi linii po zmianie wersji, a godziny przy otwarciu
przystanku lub aktualizacji widżetu. Sprawdzone dane zapisuje w plikach GZIP
w katalogu aplikacji, osobno dla każdej wersji. Opcja **Ustawienia → Rozkład jazdy →
Pobierz wszystkie przystanki** uzupełnia bieżącą wersję do pracy offline.
Po przerwaniu aplikacja ponownie wykorzystuje poprawnie zapisane przystanki.
Katalog zachowuje punkty techniczne potrzebne do rysowania tras. W wersji 388
wartość 0 w polu o indeksie 10 w GetMapBusStopList oznacza brak godzin dla całego
przystanku. Dla starszych odpowiedzi bez tego pola aplikacja używa listy linii.
Jeśli tylko niektóre linie mają puste tabele, po odczycie rozkładu aplikacja
zapamiętuje te wykluczenia osobno dla danej wersji. Liczba przystanków linii
pochodzi z wykazu i może się zmniejszyć po pobraniu godzin.

Nazwy kierunków z GetTracks i GetBusStopTimeTable mogą się różnić. Wybór na mapie
korzysta z identyfikatora wariantu danej linii. Gdy wariantu brakuje w GetTracks,
aplikacja pobiera przebieg przykładowego kursu z GetTripTimeTable przy pierwszym
otwarciu i zapisuje go do użytku offline. Pobranie wszystkich godzin nie obejmuje
wszystkich takich przebiegów ani kafelków OpenStreetMap.

Dla tego samego przystanku, linii i daty z godziną aplikacja może doprecyzować
kierunek na podstawie jednoznacznego wpisu tablicy bez pojazdu. Nie utożsamia
prognoz minutowych z godzinami planowymi. Widżet ulubionych korzysta z ostatniej
tablicy przez maksymalnie minutę od jej pobrania. Jeśli dopasowanie jest niemożliwe,
oznacza kierunek planowy. Nie odpytuje serwera o prognozę dla każdego przystanku.

Portal podaje bieżący typ dnia. Dla dat bez potwierdzonego typu aplikacja przyjmuje
RS w dni robocze, SO w soboty oraz NS w niedziele i polskie święta ustawowe.
Specjalne zmiany organizacji ruchu mogą odbiegać od tych reguł. Zakładka
„Rozkład jazdy” na przystanku udostępnia wszystkie typy dni przekazane przez portal.

## MyBus i Szczecin

Adresy operatorów MyBus są w `CityConfig.kt`. Protokół i historyczny przykład
Wałbrzycha opisuje [REVERSE_ENGINEERING.md](REVERSE_ENGINEERING.md).
MyBus używa własnej bazy SQLite oraz XML. Gdy PingService zwraca błąd,
MyBus nie może otworzyć sesji. Zapisany wcześniej rozkład nadal działa offline.

Szczecin korzysta z GTFS i GTFS-Realtime ZDiTM. Adresy, import ZIP i odczyt
protobuf są w `ZditmGtfs.kt`. Plik `app/src/main/assets/data/walbrzych_stops.json`
pozostaje przykładem danych i nie ogranicza liczby przystanków w aplikacji.

## Śledzenie kursu i mapy w wersji 2.0.1

Po wybraniu kursu na tablicy aplikacja zapamiętuje źródło, linię i identyfikator
kursu na żywo. Zmiana prognozy aktualizuje powiadomienie i termin zakończenia
śledzenia. Przy utracie połączenia aplikacja zachowuje ostatnią prognozę.

Dla kursu wybranego z rozkładu najpierw sprawdza dokładną godzinę, linię
i kierunek. Jeśli portal podaje już tylko minuty, aplikacja może przypisać
prognozę do odjazdu, gdy jest jedna pasująca prognoza w granicach pięciu minut
od planu i nie ma innego planowego odjazdu tej linii w tym kierunku w granicach
dziesięciu minut. To oszacowanie. Gdy wynik jest niejednoznaczny, pozostaje
godzina planowa. Po powiązaniu z kursem aplikacja wymaga zgodności identyfikatora.

Na mapie wariantu linii aplikacja sprawdza listę pozostałych przystanków z
CNR_GetVehicleTimeTable. Wspólna końcówka kilku znanych wariantów nie pozwala
wskazać jednego z nich. Takich pojazdów aplikacja nie pokazuje na mapie wariantu.
Mapa pojedynczego pojazdu pozostaje dostępna z tablicy.

Po zapisaniu nowego katalogu aplikacja usuwa dane starsze niż poprzednia wersja.
Poprzednią wersję zachowuje dla otwartych ekranów.
