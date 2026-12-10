# Laboratorium architektur — plan pilotażu

> **Czym ten plik JEST:** planem modułu Maven, w którym bounded contexty portalu i security
> spotykają się do warstwy orchestration włącznie, na atrapach w pamięci. Moduł porównuje kształty
> procesów przechodzących przez kilka kontekstów (jedna transakcja, saga, choreografia) i podziały
> na wdrożenia, zanim zapadnie decyzja o architekturze i zanim powstanie ciężki test e2e.
> Pilotaż: zamknięcie konta.
>
> **Czym NIE jest:** decyzją o architekturze. Produktem jest materiał do decyzji: tabela, który
> projekt dotrzymuje których obietnic, w których układach i za jaką cenę.
>
> **Stan wejściowy:** 05.12.2026, każdy bounded context ma warstwę orchestration
> (`shared/todo.md` §10). Właściciel tego dnia: „Co by było gdyby objąć wszystkie Bounded Contexty
> do warstwy orchestrate w jeden maven projekt, w którym badalibyśmy różne architektury jeszcze
> zanim podejmiemy decyzję o wyborze architektury? Chcę mieć miejsce, w którym lekko przetestuję
> wiele rzeczy zanim postawię ciężką maszynerię. Unit testy (szybkie) zanim wpadnę w architekturę
> i ciężkie testy e2e.”
>
> **Rewizja 2, 10.12.2026,** po przeglądzie planu (dziewięć niezależnych recenzji). Zmienił się
> kształt, kolejność prac i oczekiwany wynik pilotażu. Lista zmian: §11.

## W skrócie

- Laboratorium to **nowy mały moduł `portal-lab`**. `account-closure-2` i `portal-specs` zostają
  nietknięte.
- Projekty to **implementacje portu `ContentPurge`**, który produkt już ma. Obietnice to **prawa**
  wzięte z tytułów `Rule:` w `specs-2`, sprawdzane po każdej dostawie wiadomości.
- Pierwszy wynik jest znany z góry i ma wyjść **czerwony**: dzisiejsza saga niszczy treść, zanim
  konto zniknie. Laboratorium ma to pokazać z ziarnem, a potem zbadać sagę w kolejności obietnicy.
- Każdy etap ma kryterium i warunek „tu przerywamy”. Pilotaż nie wymaga żadnej zmiany w `shared`.
- Przed startem: weryfikacja zarzutów w kodzie, potem trzy decyzje z §9 (każda ma rekomendację).

---

## 1. Teza

**Klocki są, brakuje szwu między nimi.** Przegląd ustalił trzy rzeczy, na których stoi ten plan:

1. **W `specs-2` kroki Gherkina są koordynatorem.** Krok woła przypadek użycia jednej części i sam
   melduje to maszynie stanów, a ona sama usuwa konto po trzecim meldunku. Tego samego pliku nie da
   się więc puścić „z projektem jako parametrem”. Każdy z 14 scenariuszy zaczyna się od stanu
   pośredniego, którego jedna transakcja nie ma, a sagi na `AnyBroker` nie da się przesunąć o
   jeden nazwany hop.
2. **Dzisiejsza saga nie dotrzymuje obietnicy `specs-2`.** `RecordPurgeConfirmation` każe niszczyć
   (ERASE) w tej samej transakcji, w której ogłasza werdykt, a tożsamość usuwa konto dopiero po
   werdykcie (`CompletePurge`). Gdy konto odmówi, nikt nie każe przywracać: jedyne
   `commandRestore` w kodzie produkcyjnym woła sweeper po wyczerpaniu prób. `portal/todo.md`
   mówi to samo: „Dzisiejszy kod łamie tę kolejność” i „to saga ma do tego dorosnąć”.
3. **Produkt ma już szew, na którym projekty się różnią:** port `ContentPurge` w
   `security-usecase`. Jego javadoc nazywa oba projekty: saga między serwisami, transakcja w jednym
   procesie.

Wniosek: laboratorium to projekty wpięte w `ContentPurge`, obietnice jako prawa i macierz układów.
Gherkin zostaje tam, gdzie jest.

## 2. Co już jest — żeby nie budować drugi raz

| klocek | gdzie | co daje, i czego nie |
|---|---|---|
| `Estate`: `monolith()`, `microservices()`, `sharing(...)`, `everyArrangement(...)` | `shared/orchestration-test` | która część trzyma wiersze w której bazie; `DistributedTransaction`, gdy praca wymaga cofnięcia dwóch baz naraz. Odmawia, nie symuluje transakcji rozproszonej |
| `AnyBroker`: kontrakt `Delivery` × `Order`, przeciwnik na ziarnie | tamże | losuje w granicach kontraktu, w tym dostawę co najwyżej raz. Publicznie tylko `deliverAll` do końca. Wyjątek konsumenta połyka i ponawia (po 5 próbach martwa wiadomość) |
| `InMemoryBroker` | tamże | ręczny, tylko głowa kolejki, własny typ wiadomości; nie zastępuje pojedynczej dostawy w `AnyBroker` |
| `Estate.call` / `Link` | tamże | wywołanie synchroniczne w procesie albo przez sieć, którą test psuje |
| `FakeTransactions`, `InMemoryTable`, `InMemoryOutbox`, `InMemoryInbox`, `InMemoryProgress` | tamże | atrapy cofające się z transakcją; awarie wokół commitu (`failBeforeCommit`, `failAfterCommit`). Outbox oddaje brokerowi od razu przy commicie |
| atrapy portów na tabelach | test-jary `*-domain`, `security-usecase` | magazyny części, które `Estate` umie cofnąć, o ile dostaną bazę z `Estate` |
| `ClosureUnderEveryArrangementTest` na `ClosureEstate` | `portal-specs` | dzisiejsza saga: 15 układów × 2 kontrakty × 100 ziaren, prawa sagi sprawdzane na końcu przebiegu, kontrola z jedną transakcją. Stoi na `EventsRouter` z `offboarding-application`; 31 testów, 1,6 s |
| eksplorator przeplotów (`races/`) | `portal-specs` | wszystkie przeploty wyczerpująco; 17 testów, ok. 115 s |
| `account-closure-2` + `specs-2` | portal | obietnice „przed decyzją”; `ClosureProtocol` to projekt wzorcowy, wokół którego je napisano; 51 testów, ok. 1 s |
| światy orchestration (`MemesWorld`, `CommentsWorld`, `CollectionsWorld`, `SagaWorld`) | testy `*-orchestration` | okablowanie każdego serwisu; dziś niepublikowane |

**Czego brakuje:**

1. Projektów innych niż dzisiejsza saga, zmierzonych obietnicami `specs-2`.
2. Tożsamości jako części układów: zamknięcie konta zaczyna się i kończy w security.
3. Praw z `specs-2` w macierzy. Dzisiejsza macierz sprawdza prawa sagi i tylko stan końcowy, a
   główna obietnica mówi o kolejności.
4. Czasu: zegara, którym steruje test, i sweepera. Zegary są dwa: sweeper offboardingu i
   `CompensateOverduePurges` w security.
5. Outboxu ze stanem „zapisane, niewysłane” i pojedynczej dostawy w `AnyBroker`.

Punkty 4 i 5 to zmiany w `shared`. Pilotaż ich nie potrzebuje (etapy 1–3); wracają w etapie 5.

## 3. Kształt

**Trzy runnery, trzy warstwy, trzy pytania.** Żaden nie zastępuje pozostałych.

| runner | warstwa | pytanie |
|---|---|---|
| `account-closure-2` | `*-domain` + `*-usecase`, Gherkin | co obiecujemy |
| **`portal-lab`** (nowy) | do `*-orchestration`, prawa × macierz | który projekt tego dotrzymuje i gdzie |
| `portal-specs` | `*-application`, prawdziwy router i zapis wiadomości | czy wdrożony projekt działa |

- **Moduł:** `portal/portal-lab`, bez rodzica, tylko testy, dopisany do agregatora `portal/pom.xml`.
- **Granica zależności**, pilnowana nową regułą Enforcera we własnym pomie:
  - wolno: `*-domain`, `*-config`, `*-usecase`, `*-orchestration`, uczestników
    `*_account-closure` i `*_meme-deletion`, `orchestration`, `orchestration-test`, test-jary z
    atrapami;
  - nie wolno: `*-application`, `*-infrastructure`, frameworków, sterowników JDBC, klientów Kafki,
    Testcontainers.
- **Pakiety:** `world` (części na `Estate`), `designs.closure` (implementacje `ContentPurge`),
  `laws` (prawa), `matrix` (przeglądy i raport). W pilotażu bez Cucumbera.
- **Pętla:** jedno polecenie, które instaluje zmienione moduły z obu repozytoriów i uruchamia
  testy laboratorium. Samo `mvn -o -f portal-lab test` bada jary z `~/.m2`, czyli to, co
  zainstalowano ostatnio. Budżet: 15 s czasu testów według surefire, mierzony od etapu 1.
- **Nic nie jest domyślnie wyłączone.** Gdy zrobi się za wolno: najpierw pomiar, potem mniej
  ziaren, na końcu mniej układów.

## 4. Zasady

1. **Zero kopii.** Scenariusze, przypadki użycia, uczestnicy i atrapy pochodzą z artefaktów.
   Własny kod laboratorium to świat, projekty, prawa i przeglądy.
2. **Projekt to implementacja portu produktu.** Dla zamknięcia konta jest nim `ContentPurge` pod
   prawdziwym `StartAccountDeletion`. Laboratorium nie dopisuje własnego wejścia obok.
3. **Obietnice to prawa, nie kroki.** Tytuły `Rule:` ze `specs-2` są sprawdzane po każdej dostawie
   wiadomości i na końcu przebiegu, dla każdego projektu tak samo. Plików `.feature` nikt nie
   zmienia i nie dostają tagów.
4. **Komórka tabeli ma trzy wartości:** DOTRZYMUJE, ŁAMIE (prawo, układ, kontrakt, ziarno) albo
   ODMOWA (`DistributedTransaction`). Zielonych scenariuszy nie liczymy.
5. **Macierz musi umieć być czerwona.** Każde prawo ma kontrolę, która je łamie. Martwe
   wiadomości i wyjątki konsumentów liczą się jako złamanie. Naruszenie jest zapisywane w
   świecie, a nie rzucane, bo broker połyka wyjątki.
6. **Świat nie przecieka.** Każda atrapa dostaje bazę z `estate.database(część)`. Atrapa z
   własną prywatną bazą nigdy nie zgłosi `DistributedTransaction` i da fałszywą zieleń.
7. **Wynik jest plikiem pod kontrolą wersji** i jest odtwarzalny: dwa uruchomienia dają plik
   identyczny co do bajta, a każdą komórkę da się powtórzyć jednym poleceniem z ziarnem.
8. **Założenia o silniku są częścią wyniku.** Laboratorium wypisuje, czego projekt wymaga od bazy
   i brokera. Kontrakt wspólny dla atrapy i prawdziwego adaptera (`shared/todo.md` §6.1) to
   osobna praca, poza pilotażem.

## 5. Pilotaż: zamknięcie konta

**Pytanie:** który projekt dotrzymuje obietnic z `specs-2/closing-an-account.feature`, w których
układach i za jaką cenę.

**Prawa** (tytuły `Rule:` z tego pliku):

- **P1** „The account goes last, and nothing is destroyed before it”
- **P2** „If the account cannot go, everything that was hidden comes back”
- **P3** „Once the account is gone it does not come back, whatever happens to the content
  afterwards”

Pozostałe cztery reguły dochodzą po pilotażu. P2 wymaga awarii jako osi macierzy: „konto odmawia
usunięcia”.

**Projekty:**

- **R, wzorzec.** `ClosureProtocol` z `account-closure-2`: tożsamość koordynuje, konto znika w tym
  samym kroku co ostatni meldunek o ukryciu. Zostaje w swoim runnerze; w tabeli jest punktem
  odniesienia.
- **A, „naraz”.** `ContentPurge` jako jedna transakcja: treść i konto usuwane razem. Dotyka czterech
  części (`identity`, `memes`, `comments`, `collections`), czyli 15 układów.
- **B, dzisiejsza saga.** `StartAccountDeletion` → `OpenOffboarding` → uczestnicy →
  `RecordPurgeConfirmation` → `CompletePurge` albo `CompensatePurge`. Pięć części, 52 układy.
  Poniżej application drutem są porty (`SagaAnnouncer`, `ClosureAnnouncer`, potwierdzenia
  uczestników); laboratorium pisze ich implementacje na `AnyBroker`. ERASE uruchamia też kaskadę
  usunięcia mema, więc B ją zawiera.
- **B′, saga w kolejności obietnicy.** Ukryj wszystko → usuń konto → dopiero teraz niszcz; gdy
  konto odmówi, przywróć. W produkcji nie istnieje. Decyzja właściciela (§9.4).

**Oczekiwania, zapisane przed kodem:**

| projekt | P1: nic nie ginie przed kontem | P2: konto odmawia, wszystko wraca | układy |
|---|---|---|---|
| R | dotrzymuje | dotrzymuje | bez transakcji, nie dotyczy |
| A | dotrzymuje | dotrzymuje dla wierszy; obraz w magazynie obiektów nie dołączy do transakcji | 1 z 15, w 14 ODMOWA |
| B | **ŁAMIE** na części ziaren | **ŁAMIE** zawsze | wszędzie tak samo |
| B′ | ma dotrzymać | ma dotrzymać | wszędzie |

B nie otwiera transakcji przez dwie części, więc układ nie powinien zmieniać jego wyniku. Macierz
potwierdza to raz, a raport zwija identyczne wiersze.

**Wynik:** plik `portal-lab/outcomes/closing-an-account.outcomes` (projekt × prawo × układ ×
kontrakt, z ziarnem przy każdym złamaniu) oraz koszt każdego projektu w ruchomych częściach
produkcji: wiadomości na jedno zamknięcie, porty i adaptery, tabele, zegary.

## 6. Etapy

Każdy etap zatwierdza właściciel. Zielony wynik nie jest kryterium żadnego z nich.

**Etap 0 — weryfikacja i decyzje.** Bez kodu. Najpierw zarzuty z przeglądu, na których stoi ten
plan, są sprawdzane w kodzie przez niezależnych sceptyków (decyzja właściciela z 10.12; termin
wyznacza on). Potem odpowiedzi na §9.1–3. Do tego czasu realizacja nie rusza.

**Etap 1 — szkielet i projekt A.** Nowy moduł, reguła Enforcera, świat czterech części na
`Estate`, `ContentPurge` jako jedna transakcja, prawa P1 i P2, awaria „konto odmawia”.
- Kryterium: A ma werdykt w każdym z 15 układów; reguła Enforcera była raz czerwona na celowo
  dodanej zależności; plik wyników istnieje i jest identyczny w dwóch uruchomieniach; czas testów
  jest zmierzony i wpisany tutaj; zero zmian w `shared`, `account-closure-2` i `portal-specs`.
- Przerywamy, jeśli `StartAccountDeletion` nie da się złożyć poniżej application bez zmiany w
  `shared`. Znany brak: `SessionElevation` ma adaptery tylko w `security-infrastructure`, a
  dubler `OneShotElevations` leży w testach `security-application`; laboratorium pisze własnego.

**Etap 2 — projekt B na czterech częściach, punkt kontrolny.** Offboarding i trzech uczestników,
tożsamość grana ręcznie, jak w `ClosureEstate`, ale na portach zamiast routera.
- Kryterium: na prawach sagi B daje w każdym z 15 układów i przy obu kontraktach ten sam werdykt co
  `ClosureUnderEveryArrangementTest`.
- Przerywamy, jeśli różnicy nie da się wyjaśnić. Znaczy to, że drut laboratorium rozjechał się z
  produkcyjnym, i decyzja o granicy (§9.2) wraca do właściciela.

**Etap 3 — tożsamość jako piąta część, prawa P1–P3. Koniec pilotażu.** Prawdziwe
`StartAccountDeletion`, `CompletePurge` i `CompensatePurge` (z `InMemoryInbox`; `estate.runner`
daje runner bez skrzynki, więc laboratorium składa własny).
- Kryterium: każda komórka ma werdykt; złamania B mają prawo, układ, kontrakt i ziarno; raport jest
  odtwarzalny; koszt A i B jest policzony.
- Po tym etapie raport dla właściciela i decyzja o B′.

**Etap 4 — projekt B′** (osobna decyzja). Saga w kolejności obietnicy jako kod laboratorium.
- Kryterium: B′ dotrzymuje P1–P3 w każdym układzie przy obu kontraktach albo plik podaje świadka.
- Wynik idzie do ADR. Dzisiejszą sagę opisuje przyjęty ADR 0007 w `shared/docs/adr`, więc wniosek
  musi go nazwać wprost.

**Etap 5 — czas** (osobna decyzja, zmiany w `shared`). Zegar i sweeper, „zamknięcie porzucone”,
wyścig dwóch zegarów, dostawa co najwyżej raz. Wymaga pojedynczej dostawy w `AnyBroker` i outboxu
ze stanem „niewysłane”. Zmiany w kicie idą jedną addytywną paczką, uzgodnioną z sesją pracującą w
`shared`, i są wypchnięte przed commitem portalu, który ich używa.
- Kryterium: oba scenariusze „given up on” mają odpowiednik w macierzy, a wyścig zegarów ma własną
  komórkę.

**Etap 6 — kolejne procesy,** każdy z własnym kryterium:
- kaskada usunięcia mema uruchomiona samodzielnie (`TakeMemeDown`): choreografia bez orkiestratora;
- dodanie komentarza pyta memes (`AddComment` → `MemeDirectory`): synchronicznie, przez
  `Estate.call` i `Link`.

Z listy wypadły dwa procesy z poprzedniej wersji. Dziura po claimie w `PublishMeme` leży w jednym
kontekście. Nazwy autorów nie mają dziś wołającego na warstwie orchestration ani niżej.

## 7. Czego laboratorium nie udowodni

- Poziomów izolacji, blokad, zakleszczeń ani konfliktów wersji w prawdziwej bazie. Atrapy tabel
  konfliktu nie zgłaszają.
- Transakcji rozproszonej: `Estate` jej odmawia, nie symuluje (§9.5).
- Semantyki partycji i rebalansu Kafki, opóźnień.
- Mapowania JSON i HTTP, zabezpieczeń, UI, wydajności.
- Czasu, dopóki nie ma etapu 5.

To zostaje testom infrastruktury, `portal-specs` i e2e.

## 8. Ryzyka

- **Fałszywa zieleń przez stan poza `Estate`.** Zasada 4.6 i kontrola: A musi dać ODMOWĘ przy
  osobnych bazach; jeśli jest zielony, świat przecieka.
- **Drugie mapowanie wiadomości** obok `EventsRouter`. Pilnuje go punkt kontrolny etapu 2.
- **Stare jary w `~/.m2`.** Zielony wynik o poprzednim protokole. Stąd jedno polecenie pętli.
- **`shared` zmienia się pod nami** (druga sesja; CI bierze głowę `shared`). Pilotaż nie zmienia
  `shared`; późniejsze zmiany idą jedną paczką.
- **Trzeci runner.** Przyjęte świadomie: trzy warstwy, trzy pytania (§3).
- **Rozmiar.** `portal-specs` ma prawie 5000 linii Javy, których właściciel nie czyta. Kod własny
  laboratorium mierzymy po każdym etapie; gdy przekroczy rozmiar `account-closure-2` (ok. 2000
  linii), to znak, że kopiuje, zamiast składać.
- **Koszt przeszukiwania** rośnie z liczbą części: pięć to 52 układy, sześć to 203.

## 9. Decyzje do właściciela

Przed etapem 1:

1. **Forma: nowy moduł obok** (rekomendacja) zamiast `git mv account-closure-2`. Zmiana nazwy
   odwróciłaby zapisane werdykty z `portal/todo.md`: „Napędza TYLKO `*-domain` + `*-usecase`. […]
   To jest twarde ograniczenie” oraz „Czy `-2` ma ruszać `offboarding`? NIE”.
2. **Granica na orchestration** (rekomendacja), czyli bez `EventsRouter`; laboratorium pisze
   własne implementacje portów.
3. **`identity` jako część układów** (rekomendacja: tak).

Później, każda przy swoim etapie:

4. **B′:** czy laboratorium pisze sagę w kolejności obietnicy (rekomendacja: tak, po etapie 3).
5. **„Distributed” i 2PC:** trzeci projekt, czyli zatwierdzanie dwufazowe na atrapach, czy zapisany
   nie-cel (rekomendacja: nie w pilotażu; wymaga zmian w kicie).
6. **„Każdy scenariusz dwa razy” w `account-closure-2`** (`shared/todo.md` §9.S): polityka
   transakcji na `Estate` w miejscu. Wynik jest przewidywalny: dwa identyczne zielone przebiegi
   (rekomendacja: po pilotażu albo wcale).

Ten plan nie rozstrzyga pytania o jawne rodzaje scenariuszy (`AllOrNothing`, `StepByStep`,
`ReadOnly`).

## 10. Pierwszy krok

Weryfikacja zarzutów w kodzie, na słowo właściciela. Potem jedno „tak” na §9.1–3 i etap 1.

## 11. Co zmieniła rewizja 2

- **Forma:** nowy moduł zamiast zmiany nazwy `account-closure-2`.
- **Projekty** wpięte w port `ContentPurge` zamiast własnego `AllOrNothing` laboratorium.
- **Obietnice jako prawa** zamiast „jeden plik Gherkin, projekt jako parametr”; bez tagów w
  `.feature`.
- **Oczekiwanie wobec dzisiejszej sagi:** czerwona na P1 i P2, nie „zielona w każdym układzie”.
  Dawnego kryterium 2 nie dało się spełnić.
- **Doszedł projekt B′** i jawne pytanie o 2PC.
- **Kolejność:** najpierw informacja, potem migracja. Każdy etap ma kryterium i warunek
  przerwania; czas i sweeper mają własny etap ze zmianami w `shared`.
- **Poprawione fakty:** dostawa co najwyżej raz i awarie wokół commitu już są w kicie; mechanizmów
  przesuwania wiadomości jest cztery, nie dwa; `ClosureUnderEveryArrangementTest` nie może się
  przenieść, bo stoi na `offboarding-application`; atrapy tabel nie zgłaszają konfliktu wersji.
- **Usunięte:** etap „porządek”, który rozważał zniknięcie `portal-specs`; dwa procesy z etapu 4.

Sprawdzone w kodzie przy tej rewizji: kolejność ERASE i werdyktu, jedyne `commandRestore`, port
`ContentPurge`, publiczne API `AnyBroker`, `InMemoryBroker` i `FakeTransactions`, importy
`ClosureEstate`, brak osiągalnego dublera `SessionElevation`. Przyjęte z recenzji, do
potwierdzenia przy etapach: liczba 14 ODMÓW dla A, zachowanie outboxu względem sweepera, wyścig
dwóch zegarów.
