# Laboratorium: zamknięcie konta

Alice zamyka konto. Jej memy, komentarze i zapisane referencje leżą w trzech innych
serwisach, a konto w czwartym. W jakiej kolejności to wszystko usuwać, żeby nic nie przepadło
przedwcześnie i nic nie zostało na zawsze — niezależnie od tego, jak rozłożymy bazy danych i jak
źle zachowa się broker?

Laboratorium odpowiada na to pytanie bez Dockera, bez Kafki i bez HTTP. Bierze prawdziwe
scenariusze i przypadki użycia z modułów portalu i `shared` (do warstwy orchestration, niżej nie
schodzi — pilnuje tego Enforcer w `pom.xml`). Puszcza je na atrapach w pamięci, w każdym układzie
baz, przy dwóch kontraktach brokera, sto razy z innym ziarnem. Każdy przebieg jest sprawdzany
trzema prawami.

## Wynik w minutę

Otwórz [`outcomes/closing-an-account.outcomes`](outcomes/closing-an-account.outcomes). Pierwsza
tabela to cała odpowiedź:

- **B′ ma same ✓.** To projekt, który pilotaż miał znaleźć.
- **B, czyli dzisiejsza saga, łamie P1 i P2.** Najmocniejszy świadek nie zależy od żadnej
  sztuczki brokera: gdy konto odmówi odejścia, tożsamość po 12 minutach je odblokowuje, a treści
  już nie ma.
- **A dotrzymuje praw, ale da się go wdrożyć w jednym układzie z piętnastu** — tylko wtedy, gdy
  wszystko leży w jednej bazie.

Pod tabelą są szczegóły: gdzie dokładnie padł werdykt i pierwszy świadek złamania razem z
komendą, która go odtwarza. Na końcu jest koszt każdego projektu w ruchomych częściach produkcji.

## Trzy prawa

Kod: [`laws/Law.java`](src/test/java/com/jrobertgardzinski/portal/lab/laws/Law.java).

- **P1. Konto odchodzi ostatnie, a przed nim nic nie ginie.** Póki konto istnieje, nie wolno
  zniszczyć żadnego mema, komentarza, referencji ani głosu. Ukrycie to nie zniszczenie.
  Sprawdzane po każdej dostawie.
- **P2. Jeśli konto nie może odejść, wraca wszystko, co ukryto.** Alice może się zalogować,
  a jej treści, głosy, drugi składnik i kody są tam, gdzie były. Sprawdzane na końcu przebiegu,
  w którym coś poszło źle, a konto zostało. W pozostałych przebiegach prawo „nie dotyczy”.
- **P3. Konto, które zniknęło, nie wraca.** Sprawdzane po każdej dostawie.

## Trzy projekty

- **A — wszystko naraz** ([`AllInOneTransaction`](src/test/java/com/jrobertgardzinski/portal/lab/design/AllInOneTransaction.java)):
  całe zamknięcie w jednej transakcji tożsamości. `Architecture` nie udaje transakcji rozproszonych,
  tylko odmawia, więc w każdym układzie z więcej niż jedną bazą A dostaje ODMOWĘ.
- **B — dzisiejsza saga** ([`ContentFirstSaga`](src/test/java/com/jrobertgardzinski/portal/lab/design/ContentFirstSaga.java)):
  offboarding każe ukryć (MARK), a po potwierdzeniach zniszczyć (ERASE). Tożsamość usuwa konto,
  gdy portal powie, że skończył. Kleje offboardingu i tożsamości są porównane z produkcyjnym
  `EventsRouter` w `portal-specs` (`LabGlueAgreesWithTheRouterTest`).
- **B′ — saga w kolejności obietnicy** ([`AccountFirstSaga`](src/test/java/com/jrobertgardzinski/portal/lab/design/AccountFirstSaga.java)):
  najpierw wszystko ukryj, potem usuń konto, dopiero wtedy zniszcz treść. Gdy konto odmówi,
  przywróć. Dochodzą dwie reguły:
  - kto ukryje po fakcie, słyszy los sprawy jeszcze raz;
  - odmowa usunięcia kończy sprawę jako „konto zostaje”.
  
  Wymaga to trzech nowych zdań między offboardingiem a tożsamością. Są wypisane w pliku wyników.

## Co może pójść źle

Każdy projekt przechodzi pięć przebiegów (druga kolumna pliku wyników):

| przebieg | co się dzieje |
|---|---|
| `NONE` | konto odchodzi, czas stoi |
| `ACCOUNT_REFUSES` | usunięcie konta rzuca wyjątek |
| `A_PART_IS_SILENT` | collections nie odpowiada do końca, a alice w tym czasie zdejmuje mem, który zamknięcie już ukryło |
| `MARK_UNSENT` | relay outboxu offboardingu stoi do 11. minuty |
| `CLOCKS_RACE` | tożsamość poddaje się po 6 minutach, a collections wraca dopiero w 7. |

Poza `NONE` biegną zegary: 30 tyknięć po 30 s, które broker losuje między resztą wiadomości.
Potem zegar tyka dalej, aż świat ucichnie. W każdym tyknięciu działa zadanie tożsamości
(`CompensateOverduePurges`) i sweeper projektu.

Każdy przebieg idzie w każdym układzie baz (części rozłożone na bazy na wszystkie sposoby:
15 dla A, 52 dla B i B′) i przy dwóch kontraktach brokera: at-least-once z kolejnością w kluczu
oraz at-least-once bez kolejności.

**Jedno zastrzeżenie, zanim uwierzysz każdemu świadkowi B.** `AnyBroker` z `orchestration-test`
celowo zna tylko kontrakt, nie produkt. Duplikat może u niego przyjść w dowolnym momencie, także
po późniejszych wiadomościach tego samego klucza. Kafka po awarii czyta od zatwierdzonego
offsetu, więc po powtórzonym MARK przyszedłby jeszcze raz RESTORE. Część świadków B (MARK
dostarczony ponownie po RESTORE i ukrywający treść na zawsze) zależy od tej różnicy. Werdykt
B′ od niej nie zależy, a najmocniejsze świadki B też nie.

## Jak to sprawdzić

Wszystko z korzenia portalu, offline:

```sh
# całe laboratorium (macierz ok. 19 s)
./mvnw -o -pl portal-lab -am test -Dtest='com.jrobertgardzinski.portal.lab.**' -Dsurefire.failIfNoSpecifiedTests=false

# to samo plus porównanie klejów z produkcyjnym EventsRouter
./mvnw -o -pl portal-specs -am test -Dtest='LabGlueAgreesWithTheRouterTest,com.jrobertgardzinski.portal.lab.**' -Dsurefire.failIfNoSpecifiedTests=false

# jedna komórka, jedno ziarno: każdy stan, na którym czytano prawa (komenda jest przy każdym świadku)
./mvnw -o -pl portal-lab -am test -Dtest='ClosingAnAccountTest#one_cell' -Dsurefire.failIfNoSpecifiedTests=false \
    -Dlab.cell='B/1/AT_LEAST_ONCE_PER_KEY/ACCOUNT_REFUSES/0'
```

Plik wyników jest pod kontrolą wersji. Gdy zmieni się choć jeden werdykt, test się czerwieni.
Po przeczytaniu różnicy nowy wynik zatwierdzasz przez `-Dlab.approve=true`. Plik jest taki sam w
każdym przebiegu i na każdej maszynie.

## Trasa po kodzie

Kod leży w `src/test/java/com/jrobertgardzinski/portal/lab/`. Kolejność, w której czyta się
najprzyjemniej:

1. `laws/Law.java` — trzy prawa, każde to funkcja dwóch zdjęć świata.
2. `world/World.java` — świat: alice i bob z tła specyfikacji, części na `Architecture`, zegar,
   kaskada usunięcia mema.
3. `world/Wire.java` — drut między częściami: tematy, grupy konsumentów, wstrzymane posty
   („niewysłane”), części, które nie działają, tyknięcia.
4. `matrix/Run.java` — jeden przebieg od zasiewu do ciszy, z prawami czytanymi po drodze.
5. `design/AllInOneTransaction.java`, `ContentFirstSaga.java`, `AccountFirstSaga.java` — trzy odpowiedzi. B′ czyta się
   najlepiej od klas wewnętrznych `Open`, `Record`, `Decide` i `Sweep`.
6. `matrix/ClosingAnAccountTest.java` — macierz i plik wyników.

Testy, które pilnują, żeby zielone nie było puste:

- `ControlsTest` — dla każdego prawa projekt, który je łamie, i dowód, że świat nie przecieka.
- `AccountFirstSagaTest` — B′ naprawdę usuwa, naprawdę przywraca, a bez każdej z dwóch reguł łamie
  P2.
- `TimeTest`:
  - oba scenariusze „given up on” ze specyfikacji;
  - wyścig zegarów;
  - pytanie sweepera, czy MARK już wyszedł — kontrola bez tego pytania jest czerwona.
- `CheckpointTest`, `IdentityCheckpointTest` — B w laboratorium robi to samo, co B w
  `portal-specs`.

## Czego laboratorium nie udowodni

Izolacji i blokad prawdziwej bazy, semantyki Kafki (zob. zastrzeżenie wyżej), JSON-a, HTTP, UI
ani wydajności. Pełna lista i historia etapów jest w [`PLAN-LABORATORIUM.md`](../PLAN-LABORATORIUM.md).
