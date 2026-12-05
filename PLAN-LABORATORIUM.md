# Laboratorium architektur — plan pilotażu

> **Czym ten plik JEST:** planem jednego modułu Maven, w którym wszystkie bounded contexty portalu
> i security spotykają się do warstwy orchestration włącznie, na atrapach w pamięci. Moduł ma
> porównywać kształty procesów przechodzących przez kilka kontekstów (jedna transakcja, saga,
> choreografia) i podziały na wdrożenia, zanim zapadnie decyzja o architekturze i zanim powstanie
> ciężki test e2e. Do tego pilotaż: zamknięcie konta w dwóch projektach.
>
> **Czym NIE jest:** decyzją o architekturze. Produktem laboratorium jest materiał do decyzji:
> tabela, który projekt dotrzymuje których obietnic w których układach, i ile to kosztuje.
>
> **Stan wejściowy:** 05.12.2026, każdy bounded context ma warstwę orchestration
> (`shared/todo.md` §10). Właściciel tego dnia: „Co by było gdyby objąć wszystkie Bounded Contexty
> do warstwy orchestrate w jeden maven projekt, w którym badalibyśmy różne architektury jeszcze
> zanim podejmiemy decyzję o wyborze architektury? Chcę mieć miejsce, w którym lekko przetestuję
> wiele rzeczy zanim postawię ciężką maszynerię. Unit testy (szybkie) zanim wpadnę w architekturę
> i ciężkie testy e2e.”

---

## 1. Teza

**Większość klocków już jest.** Laboratorium to najpierw przeprowadzka i zebranie w jedno miejsce,
a dopiero potem nowy kod. Dziś te klocki są rozrzucone po trzech miejscach, które nie widzą się
nawzajem:

- mechanizm układów i brokera jest w `shared/orchestration-test`,
- obietnice „przed decyzją” są w `account-closure-2`, ale jego świat nie otwiera żadnej transakcji,
- saga na wszystkich układach jest w `portal-specs`, ale „po decyzji”: przez router z
  `offboarding-application`.

Dlatego punkt „każdy scenariusz dwa razy” z `shared/todo.md` §9.S wciąż czeka: tam, gdzie są
obietnice, nie ma transakcji, a tam, gdzie są transakcje, jest już wybrany projekt.

## 2. Co już jest — żeby nie budować drugi raz

| klocek | gdzie | co daje | skąd |
|---|---|---|---|
| `Estate`: `monolith()`, `microservices()`, `sharing(...)`, `everyArrangement(...)` | `shared/orchestration-test` | która część trzyma wiersze w której bazie; `DistributedTransaction`, gdy praca wymaga cofnięcia dwóch baz naraz | shared `161d2870`, `e7f4364d` (27–28.11) |
| `AnyBroker`, kontrakt `Delivery` × `Order`, przeciwnik na ziarnie | tamże | broker, który robi wszystko, na co pozwala jego kontrakt, i nic ponad to | shared `28f12266` (28.11) |
| `Estate.call` / `Link` | tamże | wywołanie synchroniczne: w procesie albo przez sieć, którą test psuje (odmowa, zgubiona odpowiedź) | tamże |
| `FakeTransactions`, `InMemoryTable`, `InMemoryOutbox`, `InMemoryInbox`, `InMemoryProgress` | tamże | atrapy, które cofają się razem z transakcją | 27.11 |
| atrapy portów na tabelach | test-jary `*-domain` | magazyny części, które `Estate` umie cofnąć | portal `7181110` |
| `ClosureUnderEveryArrangementTest` | `portal-specs` | saga zamknięcia konta: 15 układów × 2 kontrakty × 100 ziaren, plus kontrola z jedną transakcją (zielona w 2 z 15) | portal `c4a4c25`, `b622ac7`; 31 testów, **1,6 s** |
| eksplorator przeplotów (`races/`: `Wire`, `Scheduler`, `Explorer`, prawa) | `portal-specs` | wszystkie przeploty, które dopuszcza transport, wyczerpująco | `PLAN-P20-WYSCIGI.md`; 17 testów, **~115 s** |
| `account-closure-2` + `specs-2` | portal | obietnice zamknięcia konta i usunięcia mema „przed decyzją”; protokół jako maszyna stanów z rysunku | 51 testów, **~1 s** |
| warstwy orchestration | każdy serwis | 68 scenariuszy: security 38, memes 17, comments 6, collections 4, offboarding 3 | 05.12 |

**Czego brakuje:**

1. Jednego miejsca, w którym obietnice „przed decyzją” spotykają transakcje i układy (§1).
2. Drugiego projektu. Dziś pełnoprawnym projektem jest tylko saga; jedna transakcja istnieje
   wyłącznie jako kontrola, czyli test, który ma być czerwony. Nikt nie puścił jej przez obietnice
   z `specs-2`.
3. Security jako części układów. W `ClosureUnderEveryArrangementTest` tożsamość jest tylko
   słuchaczem werdyktu, a zamknięcie konta zaczyna się i kończy w niej.
4. Tego, czego `Estate` jeszcze nie symuluje (§9.S): sweepera (timeouty, ponowienia, RESTORE),
   awarii bazy wokół commitu, dostawy co najwyżej raz.
5. Jednego modelu transportu. Są dwa: `Wire` z eksploratorem (wyczerpujący, wolny) i `AnyBroker`
   (losowy na ziarnie, szybki).

## 3. Kształt modułu

- **Nazwa:** `portal-lab` (propozycja). Powstaje z `account-closure-2` przez `git mv`: ta sama
  filozofia „przed decyzją”, historia zostaje, a `specs-2` zostaje źródłem plików Gherkin.
- **Bez rodzica**, jak `portal-specs` i `account-closure-2`. W agregatorze `workspace-portal`
  zajmuje miejsce `account-closure-2`.
- **Granica zależności**, pilnowana Enforcerem:
  - wolno: `*-domain`, `*-config`, `*-usecase`, `*-orchestration`; uczestników sag
    `*_account-closure` i `*_meme-deletion` (nie sięgają ani do application, ani do infrastructure); biblioteki portalu i
    kernela, o ile same nie ciągną frameworka; `orchestration`, `orchestration-test`; test-jary z
    atrapami;
  - nie wolno: `*-application`, `*-infrastructure`, `org.springframework*`, `io.micronaut*`,
    `io.helidon*`, `io.quarkus*`, sterowników JDBC, klientów Kafki, Testcontainers.
- **Pakiety:**
  - `world`: części i ich atrapy na `Estate`;
  - `designs`: kształty procesów między kontekstami, np. `closure.atonce`, `closure.saga`;
  - `specs`: implementacja kroków Gherkin;
  - `matrix`: przeglądy układ × kontrakt × ziarno;
  - `protocol`: maszyna stanów z rysunku, zostaje bez zmian.
- **Pętla:** `mvn -o -f portal-lab test`, cel poniżej 15 s. Jeśli eksplorator wyczerpujący tu
  trafi (etap 5), dostaje `@Tag("races")` i **nie** jest domyślnie wyłączony, z tego samego powodu
  co w P20 §12.9: suita wyłączona domyślnie to suita, której nikt nie uruchamia. Ciasna pętla mówi
  `-Dgroups='!races'`.
- **Shared** musi być zainstalowany przed buildem (jądro, `orchestration-test`, `security-*`,
  `account-closure`), tak jak dziś dla `portal-specs`.

## 4. Zasady

1. **Zero kopii.** Scenariusze, przypadki użycia, uczestnicy i atrapy są brane z artefaktów. Własny
   kod laboratorium to wyłącznie świat (okablowanie), projekty procesów między kontekstami,
   implementacja kroków i przeglądy. Kopia scenariusza po miesiącu bada system, którego już nie ma.
2. **Laboratorium bada procesy między kontekstami, nie wnętrza kontekstów.** Rodzaj scenariusza
   wewnątrz kontekstu (`CastVote`, `SaveItem`) jest ten sam w każdym układzie, bo jego transakcja
   jest zawsze lokalna. `Estate` sprawdza deklarację w każdym układzie: `AllOrNothing`, który sięga
   do kilku części, przechodzi jako monolit i pada jako osobne serwisy. Natura scenariusza wychodzi
   w testach, ale jako sprawdzenie deklaracji, a nie zamiast niej.
3. **Jeden plik Gherkin, jedna implementacja kroków na tej warstwie;** projekt i układ to
   parametry. Scenariusz, którego projekt nie umie wyrazić, jest pominięty **tagiem**, nie po cichu.
   Przykład znany z góry: w projekcie jednej transakcji stany pośrednie („memes ukrył, comments
   jeszcze nie”) nie są obserwowalne z zewnątrz.
4. **Gherkin czyta się w kilku reprezentatywnych układach** (monolit, każda część osobno, jeden
   mieszany). Pełna macierz układ × kontrakt × ziarno to przegląd JUnit z prawami, jak
   `ClosureUnderEveryArrangementTest`, z raportem w pliku pod kontrolą wersji (jak
   `specs/races/*.outcomes`), żeby zmiana wyniku była widoczna w diffie.
5. **Każde założenie o silniku jest kontraktem**, który przechodzi i atrapa, i prawdziwy adapter
   (`shared/todo.md` §6.1). Przykłady: konflikt wersji cofa transakcję; broker może dostarczyć
   dwa razy. Laboratorium mówi, czego proces potrzebuje, a ciężki test potwierdza, że wybrana
   maszyneria to daje.

## 5. Pilotaż: zamknięcie konta w dwóch projektach

**Pytanie:** czego obietnice z `specs-2/closing-an-account.feature` wymagają od architektury?

**Części:** `identity` (security), `offboarding`, `memes`, `comments`, `collections`.
`Estate.everyArrangement` daje dla pięciu części 52 układy.

**Projekt A, „naraz”:** jeden `AllOrNothing` należący do laboratorium. Woła przypadki użycia
tożsamości i trzech części treści i w jednej transakcji usuwa konto razem z treścią. Nie potrzebuje
offboardingu. Oczekiwanie: zielony tylko w układach, w których `identity`, `memes`, `comments` i
`collections` dzielą jedną bazę, czyli w 2 z 52 (offboarding z nimi albo osobno). Wszędzie indziej
`DistributedTransaction`.

**Projekt B, „saga”:** dzisiejszy protokół, w uproszczeniu:
`StartAccountDeletion` → outbox → `OpenOffboarding` → komendy do uczestników → potwierdzenia →
`RecordPurgeConfirmation` → werdykt → `CompletePurge` albo `CompensatePurge`.
- Scenariusze idą przez `estate.runner(part)`, uczestnicy dostają `estate.database(part)`, a
  wiadomości idą przez `InMemoryOutbox` do `AnyBroker`.
- Projekt jest przeniesiony z `ClosureEstate` w `portal-specs`, ale **bez `EventsRouter`**, który
  siedzi w `offboarding-application` i używa Jacksona. Laboratorium samo mapuje wiadomość na
  scenariusz.
- Oczekiwanie: zielony w każdym układzie i przy każdym kontrakcie brokera.

**Wynik:**
- tabela projekt × układ × kontrakt brokera: zielony albo czerwony, z nazwą złamanego prawa i
  ziarnem;
- koszt każdego projektu: linie kodu laboratorium, liczba wiadomości na jedno zamknięcie,
  scenariusze `specs-2`, których projekt nie wyraża (z tagiem i powodem).

**Kryteria ukończenia:**
1. 51 dzisiejszych testów `account-closure-2` jest zielonych bez zmiany w plikach `.feature`.
2. `specs-2` jest zielone dla B w monolicie i przy osobnych bazach, a dla A w monolicie.
3. Macierz jest w raporcie, a cały moduł mieści się w 15 s.
   Szacunek: 52 układy × 2 kontrakty × 100 ziaren to ok. 10 400 przebiegów; dziś 3000 mieści się
   w 1,6 s.

## 6. Etapy

**Etap 0 — przeprowadzka.** `git mv account-closure-2 portal-lab`, zależności o warstwę
orchestration i uczestników, reguła Enforcera. Kryterium: 51 testów zielonych, bez zmian w treści
testów.

**Etap 1 — świat na `Estate`.** Atrapy części zapisują w `estate.database(part)`; tam, gdzie
istnieje scenariusz, świat woła go przez `estate.runner(part)`. Spis atrap, które jeszcze trzymają
gołą mapę zamiast tabeli (tych `Estate` nie cofnie). Kryterium: `specs-2` zielone w monolicie i
przy osobnych bazach; „każdy scenariusz dwa razy” (§9.S) po raz pierwszy coś odróżnia.

**Etap 2 — pilotaż** (§5): projekty A i B, macierz, raport.

**Etap 3 — luki symulacji z §9.S**, każda osobno i każda jako osobna decyzja:
- sweeper (timeouty, ponowienia, RESTORE) na `Estate`;
- awaria bazy wokół commitu;
- dostawa co najwyżej raz;
- uczestnik jako `AllOrNothing` z `Inbox` zamiast własnej transakcji (pytanie z
  `shared/todo.md` §10).

**Etap 4 — pozostałe procesy między kontekstami:**
- kaskada usunięcia mema (`specs-2/deleting-a-meme.feature`): choreografia bez orkiestratora;
- dodanie komentarza pyta memes (`AddComment` → `MemeDirectory`): synchronicznie, przez
  `Estate.call` i `Link`;
- publikacja mema i dziura po claimie (`PublishMeme`, `StepByStep`, enkoder obrazów jako
  `estate.remote`);
- nazwy autorów (`author-directory` → `DisplayNames` w security): odczyt synchroniczny z
  degradacją.

**Etap 5 — porządek po pilotażu.**
- Po etapie 2 `ClosureUnderEveryArrangementTest` dubluje projekt B: przenosi się do laboratorium
  albo znika.
- Eksplorator przeplotów albo przenosi się jako drugi przeciwnik obok `AnyBroker` (wyczerpujący
  zamiast losowego), albo zostaje w `portal-specs`.
- `portal-specs` zostaje tym, czym jest dziś (protokół po decyzji: router i JSON), albo znika.

Wszystkie trzy decyzje zapadają po pilotażu, nie teraz.

## 7. Czego laboratorium nie udowodni

- Poziomów izolacji, blokad i zakleszczeń, ani tego, czy prawdziwa baza zgłasza konflikt
  (SQLState 40001/40P01) tam, gdzie zgłasza go atrapa.
- Semantyki partycji i rebalansu Kafki, opóźnień.
- Mapowania JSON i HTTP, zabezpieczeń, UI.
- Wydajności.

To zostaje testom infrastruktury i e2e. Mostem między jednym a drugim są kontrakty atrap i
adapterów (§4.5).

## 8. Ryzyka

- **Trzeci runner obok dwóch.** Łagodzi to fakt, że laboratorium *jest* `account-closure-2` (po
  zmianie nazwy), a o `portal-specs` decyduje etap 5.
- **Rozjazd z produkcyjnym mapowaniem wiadomości,** bo laboratorium omija `EventsRouter`.
  Mapowanie ma własne testy w `offboarding-application`; laboratorium sprawdza protokół, nie
  format.
- **Atrapa bez cofania.** Jeśli któraś część trzyma jeszcze gołą mapę, `Estate` nie zobaczy
  przecieku. Stąd spis w etapie 1.
- **Koszt przeszukiwania** rośnie z liczbą części: sześć części to 203 układy. Gdyby pętla
  przekroczyła 15 s, pełna macierz idzie pod tag, a domyślnie leci podzbiór układów (monolit,
  osobno, mieszane z §4.4).

## 9. Decyzje do właściciela

1. **Forma:** `portal-lab` z `account-closure-2` przez `git mv` (rekomendacja) czy nowy moduł
   obok.
2. **Offboarding bez `EventsRouter`** (rekomendacja: tak, laboratorium kończy się na
   orchestration) czy z `offboarding-application`.
3. **`identity` jako piąta część układów** (rekomendacja: tak, zamknięcie zaczyna się i kończy w
   security).

## 10. Pierwszy krok

Etap 0: mały, bez zmiany zachowania, a od razu sprawdza, czy granica zależności się trzyma.
