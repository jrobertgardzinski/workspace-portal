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
> **Rewizja 3, 12.12.2026,** po weryfikacji rewizji 2 w kodzie: czterech sceptyków po kolei
> próbowało obalić twierdzenia, na których plan stoi. Z 38 żadne nie upadło, ale połowa
> wymagała poprawki. Lista zmian: §11.

## W skrócie

- Laboratorium to **nowy mały moduł `portal-lab`**. `account-closure-2` i `portal-specs` zostają
  nietknięte.
- Projekty to **implementacje portu `ContentPurge`**, który produkt już ma. Obietnice to **prawa**
  wzięte z tytułów `Rule:` w `specs-2`, sprawdzane po każdej dostawie wiadomości.
- Pierwszy wynik jest znany z góry i ma wyjść **czerwony**: dzisiejsza saga niszczy treść bez
  czekania na usunięcie konta, a gdy konto odmówi, nikt nie każe przywracać. Potwierdzone w kodzie.
- **Wszystko w pamięci.** „Baza” w tym planie to atrapa `FakeTransactions` z kitu: grupa
  repozytoriów in-memory, które cofają się razem. „Układ” mówi, które repozytoria dzielą jedną
  taką atrapę. Prawdziwej bazy nie ma; ta jest dopiero w testach infrastruktury i e2e.
- Pilotaż nie wymaga żadnej zmiany w `shared`. Czas i pojedyncza dostawa też nie.
- Decyzje przed etapem 1 zapadły 12.12 (§9). Celem pilotażu jest B′: saga w kolejności obietnicy,
  jedyna implementacja, która ma działać i w monolicie, i przy mikroserwisach.

---

## 1. Teza

**Klocki są, brakuje szwu między nimi.** Cztery ustalenia, sprawdzone w kodzie:

1. **W `specs-2` kroki Gherkina są koordynatorem.** Krok woła przypadek użycia jednej części i
   dopiero potem melduje to maszynie stanów `ClosureProtocol`, a ona sama usuwa konto po ostatnim
   meldunku o ukryciu. 8 z 14 scenariuszy zaczyna się w środku protokołu (DESTROYING albo
   RESTORING), 6 od HIDING. Ten plik nie zmierzy więc projektu: `ContentPurge.begin` to jedno
   wywołanie bez haka na pojedynczą część, a gdzie kroki same wybierają, kto i kiedy pracuje, plik
   mierzy harmonogram wybrany przez kroki. Dzisiejsza saga przeszłaby wtedy pierwszą regułę na
   życzliwym harmonogramie. `account-closure-2/README.md` deklaruje, że scenariusze mają biec dla
   każdego projektu; ten plan tej deklaracji nie realizuje.
2. **Dzisiejsza saga nie dotrzymuje obietnicy `specs-2`.** `RecordPurgeConfirmation` każe niszczyć
   (ERASE) w tej samej transakcji, w której ogłasza werdykt; tożsamość usuwa konto dopiero po
   werdykcie (`CompletePurge`), a nic nie każe uczestnikom czekać na konto. ERASE to prawdziwe
   usunięcie (wiersze, głosy, obraz po commicie); MARK i RESTORE zmieniają tylko status. Jedyne
   produkcyjne `commandRestore` woła sweeper po wyczerpaniu prób; kompensacja w security portalu o
   nic nie prosi. Saga nie gwarantuje żadnej z dwóch kolejności: na jednym harmonogramie treść
   ginie przy istniejącym koncie, na innym konto znika, gdy treść jest tylko ukryta.
3. **Udokumentowany kontrakt mówi co innego niż obietnica.** `portal/todo.md`: „Dzisiejszy kod
   łamie tę kolejność” i „to saga ma do tego dorosnąć, nie odwrotnie”. Ale przyjęty ADR 0007
   (`shared/docs/adr`) oraz javadoc `ContentPurge` i `StartAccountDeletion` opisują kolejność
   odwrotną: najpierw treść, potem konto. Projekt w kolejności `specs-2` zmienia więc
   udokumentowany kontrakt portu, nie tylko kod.
4. **Produkt ma już szew, na którym projekty się różnią:** port `ContentPurge` w `security-usecase`,
   wołany przez `CloseAccount` z `StartAccountDeletion`. Ma nawet gałąź jednej transakcji: przy
   `awaitPortalPurge=false` `BeginAccountDeletion` usuwa konto i wysyła pożegnanie w transakcji
   wołającego.

Wniosek: laboratorium to projekty wpięte w `ContentPurge`, obietnice jako prawa i macierz układów.
Gherkin zostaje tam, gdzie jest.

## 2. Co już jest — żeby nie budować drugi raz

| klocek | gdzie | co daje, i czego nie |
|---|---|---|
| `Estate`: `monolith()`, `microservices()`, `sharing(...)`, `everyArrangement(...)` | `shared/orchestration-test` | która część trzyma wiersze w której bazie. `DistributedTransaction` przy faktycznym zapisie albo otwarciu transakcji do zapisu w drugiej bazie; odczytów nie odmawia nigdy. `Estate.remote` odmawia w każdym układzie. Transakcji rozproszonej nie symuluje |
| `AnyBroker`: kontrakt `Delivery` × `Order`, przeciwnik na ziarnie | tamże | losuje w granicach kontraktu. Nie zna tematów ani grup konsumentów: wiadomość dostaje każdy subskrybent jej typu. Publicznie tylko `deliverAll` do opróżnienia. Łapie tylko `RuntimeException`: przy „co najmniej raz” ponawia i po 5. porażce odkłada martwą wiadomość, przy „co najwyżej raz” gubi ją od razu |
| `InMemoryBroker` | tamże | ręczny: dostarcza pierwsze zdarzenie, którego klucz nie jest wstrzymany (`holdNext`, `swapNext`, `duplicateNext`). Własny rekord wiadomości i losowe id; konsumenta z `AnyBroker` podpina jedna lambda. Bez kontraktu i bez martwych wiadomości |
| `Estate.call` / `Link` | tamże | wywołanie synchroniczne w procesie albo przez sieć, którą test psuje |
| `FakeTransactions`, `InMemoryTable`, `InMemoryOutbox`, `InMemoryInbox`, `InMemoryProgress` | tamże | atrapy cofające się z transakcją. Awarie wokół commitu są jednorazowe i dotyczą całej bazy. Outbox oddaje brokerowi od razu przy commicie, ale jego odbiorcą jest interfejs `Broker`, więc stan „zapisane, niewysłane” da własny buforujący `Broker`. Konfliktu wersji tabele nie zgłaszają (tylko `InMemoryProgress`) |
| `AdjustableClock` | `shared/adjustable-clock` | sterowalny zegar (`advance`, `set`); scenariusze zależne od czasu biorą `java.time.Clock` w konstruktorze |
| atrapy portów na tabelach | test-jary `*-domain`, `security-usecase` | magazyny części, które `Estate` cofa, ale tylko zbudowane konstruktorem z `FakeTransactions` z `Estate` (§4.6). Bez atrapy na tabeli: `MemeContentIndex`, `TagRepository`, `SessionElevation`, `ClosureAnnouncer` |
| `ClosureUnderEveryArrangementTest` na `ClosureEstate` | `portal-specs` | dzisiejsza saga: 15 układów × 2 kontrakty × 100 ziaren, prawa sagi na końcu przebiegu, strażnicy (martwe wiadomości, wyjątki konsumentów, dowód, że coś się stało), jedna kopia wiadomości na grupę konsumentów. Stoi na `EventsRouter` i Jacksonie; 31 testów, 1,6 s |
| eksplorator przeplotów (`races/`) | `portal-specs` | wszystkie przeploty wyczerpująco; 17 testów, ok. 115 s |
| `account-closure-2` + `specs-2` | portal | obietnice „przed decyzją” i projekt wzorcowy `ClosureProtocol`; 51 testów (14 + 4 scenariusze, 33 testy protokołu), ok. 1 s |
| światy orchestration (`MemesWorld`, `CommentsWorld`, `CollectionsWorld`, `SagaWorld`) | testy `*-orchestration` | okablowanie każdego serwisu; klasy pakietowe, żaden z tych modułów nie publikuje test-jara |

**Czego brakuje:**

1. Projektów innych niż dzisiejsza saga, zmierzonych obietnicami `specs-2`.
2. Tożsamości jako części układów: zamknięcie konta zaczyna się i kończy w security.
3. Praw z `specs-2` w macierzy, sprawdzanych po każdej dostawie. Dzisiejsza macierz sprawdza prawa
   sagi i tylko na końcu przebiegu, a główna obietnica mówi o kolejności.
4. Czasu w przebiegach. Zegar jest, ale żaden przebieg go nie przesuwa i nie uruchamia sweeperów.
   Zegary są dwa: sweeper offboardingu i `CompensateOverduePurges` w security.
5. Pojedynczej dostawy i stanu „zapisane, niewysłane”.

Punkty 4 i 5 da się zrobić po stronie laboratorium, bez zmiany w `shared`: własny buforujący
`Broker` i `AdjustableClock`. Zmiana w kicie byłaby wygodą, nie warunkiem.

## 3. Kształt

**Trzy runnery, trzy warstwy, trzy pytania.** Żaden nie zastępuje pozostałych.

| runner | warstwa | pytanie |
|---|---|---|
| `account-closure-2` | `*-domain` + `*-usecase`, Gherkin | co obiecujemy |
| **`portal-lab`** (nowy) | do `*-orchestration`, prawa × macierz | który projekt tego dotrzymuje i gdzie |
| `portal-specs` | router `offboarding-application` i Jackson nad tymi samymi uczestnikami i atrapami; tożsamość grana ręcznie | czy wdrożony router niesie sagę |

Etap 2 laboratorium to więc `ClosureEstate` bez routera; nowe są projekty A i B′ oraz tożsamość
jako część. `account-closure-2` ma już własny `ContentPurge` (`world.Closures`, wzorzec R), a
`EstateTest` w `orchestration-test` pokazuje metodę (jedna transakcja kontra saga w każdym układzie)
na częściach-zabawkach. Żaden istniejący moduł nie odpowiada na pytanie laboratorium.

- **Moduł:** `portal/portal-lab`, bez rodzica, tylko testy, dopisany do agregatora `portal/pom.xml`.
- **Granica zależności:** nowa reguła Enforcera we własnym pomie, zapisana jako **lista zakazów**
  wypisana z drzewa zależności, a nie ze wzorca nazwy:
  - grupy: `io.helidon*`, `io.micronaut*`, `org.springframework*`, `io.quarkus*`,
    `com.fasterxml.jackson*`, `org.apache.kafka*`, `org.postgresql`, `com.h2database`,
    `org.testcontainers` (list z pomów usług nie kopiujemy: memes, comments i security nie mają
    `io.helidon*`);
  - artefakty `com.jrobertgardzinski`: `*-application`, `*-infrastructure`, pięć modułów
    `infrastructure-*` z `shared` (ich frameworki są w zakresie `provided`, który nie przechodzi,
    więc zakaz grup ich nie zatrzyma) i `transactional-outbox`.

  Nie jako zamknięta lista dozwolonych: dozwolone moduły same ciągną `account-closure`,
  `purge-rule`, `observation`, `user-id`, `voting`, `memes-tags`, `memes-image`, `meme-deletion`,
  `config`, `email-*`, `password-*`, `slf4j-api`, i taka reguła byłaby czerwona od pierwszego
  buildu. Dochodzi `adjustable-clock`. Mockito wolno w zakresie testowym, ale laboratorium pisze
  własne zaślepki. Według weryfikacji (pomy czytane, Maven nieuruchamiany) nic z dozwolonego zbioru
  nie ciągnie zakazanych zależności.
- **Pakiety:** `world` (części na `Estate`), `designs.closure` (implementacje `ContentPurge`),
  `laws` (prawa), `matrix` (przeglądy i raport). W pilotażu bez Cucumbera.
- **Pętla:** z korzenia portalu `./mvnw -pl portal-lab -am test`: moduły portalu przychodzą z
  reaktora, z `~/.m2` tylko `shared`, więc instalować trzeba tylko `shared`. Samo
  `mvn -o -f portal-lab test` bada jary z `~/.m2`, a `infra-up.sh` portalu ich nie instaluje
  (`clean package`). Budżet: 15 s według raportu surefire samego `portal-lab` (`-am` testuje też
  moduły powyżej), mierzony od etapu 1.
- **Nic nie jest domyślnie wyłączone.** Gdy zrobi się za wolno: najpierw pomiar, potem mniej
  ziaren, na końcu mniej układów.

## 4. Zasady

1. **Zero kopii.** Scenariusze, przypadki użycia, uczestnicy i atrapy pochodzą z artefaktów.
   Własny kod laboratorium to świat, projekty, prawa i przeglądy. Nazwane wyjątki: dublery portów,
   których nikt nie publikuje (lista w etapie 1), i dekorator `UserRepository` dla awarii „konto
   odmawia”.
2. **Projekt to implementacja portu produktu.** Dla zamknięcia konta jest nim `ContentPurge` pod
   prawdziwym `StartAccountDeletion`. Laboratorium nie dopisuje własnego wejścia obok.
3. **Obietnice to prawa, nie kroki.** Tytuły `Rule:` ze `specs-2` są sprawdzane po każdej dostawie
   wiadomości i na końcu przebiegu, dla każdego projektu tak samo. Plików `.feature` nikt nie
   zmienia i nie dostają tagów.
4. **Komórka tabeli ma trzy wartości:** DOTRZYMUJE, ŁAMIE (prawo, układ, kontrakt, ziarno) albo
   ODMOWA (`DistributedTransaction`). Zielonych scenariuszy nie liczymy.
5. **Macierz musi umieć być czerwona i musi dowodzić, że coś zbadała.**
   - Każde prawo ma kontrolę, która je łamie.
   - Każda komórka sprawdza, że zamknięcie wystartowało (`StartAccountDeletion` odpowiedziało
     `OwnAccountClosing`) i doszło do usunięcia konta albo do odmowy. Scenariusz zwraca
     `StepUpRequired` i podobne jako wartość, a wtedy prawa byłyby spełnione pusto.
   - Broker połyka `RuntimeException`, także `DistributedTransaction` rzuconą w konsumencie, więc
     naruszenia i ODMOWY zapisuje opakowanie konsumenta, a nie wyjątek.
   - Martwe wiadomości i wyjątki konsumentów liczą się jako złamanie, z jednym wyjątkiem: werdykt,
     który odrzuca odmawiające konto, to zamierzona awaria (§5).
6. **Świat nie przecieka.** Każda atrapa powstaje konstruktorem przyjmującym `FakeTransactions` z
   `estate.database(część)`. Prywatną bazę dają nie tylko konstruktory bezargumentowe, ale też
   `FakeUserRepository(Clock)`, `FakeSessionRepository(Clock)`, `FakeMailedLinkRepository(Clock)`,
   `FakeMemeErasure(Map)` i `FakeCommentErasure(List)`; poza tabelami stan trzymają
   `FakeVoteRepository(Map)` i `FakeCommentVotes(Map)`. Dublery pisane przez laboratorium leżą na
   `InMemoryTable` w bazie swojej części.
7. **Wynik jest plikiem pod kontrolą wersji i jest odtwarzalny.** Dwa uruchomienia dają plik
   identyczny co do bajta, a każdą komórkę da się powtórzyć jednym poleceniem z ziarnem. Dziś to
   nie zachodzi, więc warunki:
   - kolejność ogłoszeń COMMENTS_DELETED zależy od soli JVM (`Map.copyOf` w
     `PurgeUserComments.Purged`): przed etapem 2 poprawka w `comments-usecase` (portal) albo zasiew
     z komentarzami odchodzącego pod jednym memem. **Postanowione 12.12: poprawka** (zasiew
     ukryłby niedeterminizm, który ma też produkcja);
   - plik nie drukuje identyfikatorów sagi ani użytkownika (losowe UUID) i sortuje każdy zbiór;
   - kod laboratorium nie iteruje po `Set.of`, `Map.of` ani `Set.copyOf`.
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

Pozostałe cztery reguły dochodzą po pilotażu.

**Co prawa znaczą w laboratorium:**

- **„Zniszczone”** to brak wiersza w magazynie atrapy po zatwierdzeniu, plus wycofane głosy
  odchodzącego. Magazynu obiektów na tej ścieżce nie ma: bajty mema są polem wiersza i cofają się
  razem z nim.
- **„Wraca”** obejmuje treść (memy, komentarze i referencje widoczne jak przed zamknięciem) oraz
  konto istniejące i odblokowane. Sesje do prawa nie należą: każdy projekt wieloetapowy unieważnia
  je przy blokadzie i żaden ich nie przywraca. Czy należą drugi składnik, kody odzyskiwania i
  linki z maili, rozstrzyga właściciel (§9.4).
- P1 i P2 liczą tylko wiersze, których nie zabrała cudza kaskada. Pilotaż nie uruchamia
  zdejmowania memów przez postronnych.

**Awaria „konto odmawia”.** W produkcji to nie odpowiedź, tylko wyjątek z `deleteByEmail` w
transakcji `CompletePurge`: cofnięcie i ponowna dostawa. W laboratorium to trwały przełącznik we
własnym dekoratorze `UserRepository`, jak `Accounts.refuseDeletion()` w `account-closure-2` (tamtej
klasy nie da się użyć, a `FakeUserRepository` jest `final`). Haki kitu się nie nadają:
`failBeforeCommit` jest jednorazowy i trafia w najbliższą transakcję całej bazy, więc ponowna
dostawa by się udała.

**Projekty:**

- **R, wzorzec.** `ClosureProtocol` z `account-closure-2`: tożsamość koordynuje, konto znika w tym
  samym kroku co ostatni meldunek o ukryciu. Zostaje w swoim runnerze i w tabeli jest punktem
  odniesienia. Pilnuje kolejności meldunków w grze kroków; sam niczego nie nakazuje ani nie
  blokuje.
- **A, „naraz”.** Jedna transakcja na bazie identity:
  - MARK i ERASE każdej części (`MarkUserContentForErasure` + `PurgeUserContent`, to samo dla
    komentarzy i referencji). Przypadku „usuń wszystko” produkt nie ma, a samo ERASE niszczy tylko
    to, co oznaczono;
  - potem istniejąca gałąź `awaitPortalPurge=false` w `BeginAccountDeletion`: usuwa konto i
    wysyła pożegnanie, a nie gołe `DeleteAccount`, które zaniżyłoby koszt A;
  - identyfikator użytkownika czytany przed usunięciem konta; reguła usuwania podana jawnie
    (`PurgeRule.Delete`), bo domyślna reguła komentarzy to ANONYMIZE_AUTHOR.

  Cztery części, 15 układów.
- **B, dzisiejsza saga.** `StartAccountDeletion` → `OpenOffboarding` → uczestnicy →
  `RecordPurgeConfirmation` → `CompletePurge` albo `CompensatePurge`. Pięć części, 52 układy.
  Poniżej application drutem są porty i klej:
  - porty, których implementację laboratorium pisze samo, na `AnyBroker`: `SagaAnnouncer` (6
    metod, w tym `markStillWaiting`), `ClosureAnnouncer`, `ContentPurge` (adapter nad
    `BeginAccountDeletion`), `ClosureConfirmations` (jedna klasa dla memes i comments),
    `MemeEvents`, `CommentEvents`. Collections nie ma portu potwierdzeń: potwierdzenie z
    `ClosureOutcome.Reserved` składa dziś konsument w infrastrukturze. `RenderingAnnouncer` z
    test-jara `offboarding-application` wyklucza granica;
  - klej bez portu, który dziś leży w application i infrastructure, w sześciu miejscach: fakt →
    `OpenOffboarding`; potwierdzenie → `RecordPurgeConfirmation` z nazwą uczestnika ze źródła;
    wywołanie `SagaAnnouncer` → komenda dla każdego uczestnika z regułą jego osi; `Reserved` →
    potwierdzenie collections; werdykt → `CompletePurge` albo `CompensatePurge` przez `runOnce` ze
    skrzynką; MEME_DELETED i COMMENTS_DELETED → uczestnicy usuwania;
  - jedna kopia wiadomości na grupę konsumentów i klucz „grupa + temat + klucz rekordu”, jak
    `ClosureEstate`. Inaczej wyjątek jednej części ponawia dostawę u pozostałych, a kontrakt
    PER_KEY znaczy co innego niż w `ClosureUnderEveryArrangementTest`.
- **B′, saga w kolejności obietnicy.** Ukryj wszystko → usuń konto → dopiero teraz niszcz; gdy
  konto odmówi, przywróć. Z dzisiejszych portów się jej nie złoży: potrzeba co najmniej dwóch
  nowych zdań („konto zniknęło”, „konto zostało”), których nie ma w `ClosureMessages`,
  `ClosureAnnouncer` ani `SagaAnnouncer`, i nowych scenariuszy po obu stronach. Z B dzieli tylko
  uczestników i przypadki użycia. Decyzja właściciela (§9.5).

**Zamknięcia w pilotażu są własne (initiatedBy SELF) i bez polityki.** Polityka przechodzi przez
`SagaAnnouncer` jako nieprzezroczysty JSON, a regułę swojej osi wyciąga z niej Jackson, którego
granica zakazuje. P1–P3 polityki nie potrzebują; reguła o zamknięciu przez administratora tak
(§9.8).

**Kaskada usunięcia mema** należy do A i B, ale tylko jeśli laboratorium ją okabluje:
`PurgeUserContent` ogłasza MEME_DELETED przez port, COMMENTS_DELETED ogłasza uczestnik komentarzy
(nie przypadek użycia), a słuchaczami są `CommentsDeletionParticipant` i
`CollectionsDeletionParticipant`, jak w `ClosureEstate`.

**Oczekiwania, zapisane przed kodem:**

| projekt | P1: nic nie ginie przed kontem | P2: konto odmawia, wszystko wraca | układy |
|---|---|---|---|
| R | dotrzymuje kolejności meldunków | treść wraca; drugi składnik, kody odzyskiwania i linki z maili przepadają; część, która ukryła po poddaniu się, zostaje ukryta | bez transakcji, nie dotyczy |
| A | dotrzymuje | dotrzymuje (cofnięcie transakcji) | 1 z 15, w 14 ODMOWA |
| B | **ŁAMIE** na części ziaren | **ŁAMIE** zawsze | wynik ten sam w każdym układzie |
| B′ | ma dotrzymać | ma dotrzymać | wszędzie |

- „A: 1 z 15” zachodzi tylko wtedy, gdy odchodzący ma wiersze w memes, comments i collections:
  `Estate` odmawia przy zapisie, nie przy odczycie, a uczestnik collections nie otwiera
  transakcji. Tło `specs-2` ten warunek spełnia; bez zapisanych referencji wyszłoby 2 z 15.
- B nie otwiera transakcji przez dwie części, więc układ nie zmienia jego wyniku; zmieniają go
  kontrakt i ziarno. Raport zwija identyczne wiersze.
- Wynik B dla P2 to model bez zegara tożsamości. W produkcji po 12 minutach konto zostaje
  odblokowane i idą przeprosiny, a treść jest już skasowana (`ContentErasedAfterCompensation`).
  To pokaże dopiero etap 5.

**Wynik:** plik `portal-lab/outcomes/closing-an-account.outcomes` (projekt × prawo × układ ×
kontrakt, z ziarnem przy każdym złamaniu) oraz koszt każdego projektu w ruchomych częściach
produkcji: wiadomości na jedno zamknięcie, porty i adaptery, scenariusze, tabele, zegary.
Pożegnanie przez outbox liczy się do kosztu A.

## 6. Etapy

Każdy etap zatwierdza właściciel. Zielony wynik nie jest kryterium żadnego z nich.

**Etap 0 — weryfikacja i decyzje.** Zrobiony 12.12: weryfikacja w kodzie (§11) i decyzje §9.1–4.

**Etap 1 — szkielet i projekt A.** Nowy moduł, reguła Enforcera, świat czterech części na
`Estate`, projekt A, prawa P1 i P2, awaria „konto odmawia”.
- Dublery, które laboratorium pisze samo, bo nikt ich nie publikuje: `SessionElevation` na tabeli
  w bazie identity (zużycie ma się cofać z transakcją), `RolesOf` (tylko droga administratora),
  `ClosureAnnouncer`, `MemeContentIndex`, `TagRepository`, `MemeEvents` i `CommentEvents` (do
  outboxu w bazie transakcji) oraz dekorator `UserRepository` z odmową. Reszta ma atrapy w
  opublikowanych test-jarach.
- Dwie kontrole szczelności:
  1. przy osobnych bazach A dostaje ODMOWĘ, na zasiewie z treścią w każdej części;
  2. w monolicie A z odmową konta zostawia sesje, drugi składnik, kody odzyskiwania, linki i
     podniesienie sesji takie, jakie były, i nie oddaje brokerowi żadnej wiadomości.

  Pierwsza łapie przeciek po stronie treści, druga po stronie tożsamości.
- Kryterium: A ma werdykt w każdym z 15 układów; obie kontrole szczelności zielone; reguła
  Enforcera była raz czerwona na celowo dodanej zależności; plik wyników jest identyczny w dwóch
  uruchomieniach; czas testów jest zmierzony i wpisany tutaj; zero zmian w `shared`,
  `account-closure-2` i `portal-specs`.
- Przerywamy, jeśli `StartAccountDeletion` nie da się złożyć poniżej application bez zmiany w
  `shared`. Weryfikacja z 12.12 mówi, że da się.
- **Wynik 12.12: zrobiony.**
  - A dotrzymuje P1 i P2 w jednym układzie z 15 (wszystko w jednej bazie), w 14 ODMOWA, przy obu
    kontraktach. Zgodnie z tabelą oczekiwań. Plik: `portal-lab/outcomes/closing-an-account.outcomes`.
  - Obie kontrole szczelności zielone. Kontrole praw: projekt, który niszczy i połyka odmowę konta,
    łamie P1; projekt, który tylko ukrywa i połyka odmowę, łamie samo P2; projekt, który nic nie
    robi, daje błąd pustego przebiegu, a nie werdykt.
  - Enforcer czerwony na dopisanym `comments-application`, pom przywrócony.
  - Plik wyników identyczny co do bajta w dwóch uruchomieniach.
  - Czas: testy laboratorium 1,0 s według raportu surefire (macierz 0,84 s: 6000 przebiegów);
    pętla `./mvnw -o -pl portal-lab -am test` z korzenia portalu 10,5 s ściany.
  - Zero zmian w `shared`, `account-closure-2` i `portal-specs`.
  - Odstępstwa i doprecyzowania: zasiew ma ponad tło `specs-2` głosy alice (na memie i komentarzu
    boba), żeby „zniszczone” obejmowało głosy. Kaskada nie jest okablowana: MEME_DELETED i
    COMMENTS_DELETED trafiają do brokera, nikt ich nie słucha (etap 2). Opakowania konsumenta
    jeszcze nie ma, bo nie ma konsumentów. Koszt A liczy etap 3.

**Etap 2 — projekt B na czterech częściach, punkt kontrolny.** Offboarding i trzech uczestników,
tożsamość grana ręcznie, jak w `ClosureEstate`, ale na portach zamiast routera. Jedna kopia
wiadomości na grupę, kaskada okablowana, warunki odtwarzalności z §4.7 spełnione.
- Kryterium: na prawach sagi B daje w każdym z 15 układów i przy obu kontraktach ten sam werdykt co
  `ClosureUnderEveryArrangementTest`.
- Ten punkt kontrolny jest jednostronny. Wzorzec jest zielony we wszystkich 30 komórkach, ma stały
  zegar, nie uruchamia sweepera i wysyła jeden poprawny fakt bez polityki, a fakt tożsamości,
  odczyt komend i konsumenta collections pisze sam `ClosureEstate`. Łapie więc tylko różnicę, która
  psuje szczęśliwą ścieżkę, i na części skoków porównuje klej laboratorium z klejem `portal-specs`,
  nie z produkcją. Dlatego dwa dodatki:
  - przypadek czerwony: celowo zepsute mapowanie (np. nowe id faktu przy każdej dostawie) musi dać
    ŁAMIE;
  - klej offboardingu dostaje test porównawczy z `EventsRouter` na tych samych wejściach: zła para
    źródło × typ, brak id, `sagaId` pusty albo zepsuty, polityka ponad 8 KiB, `initiatedBy`,
    ścieżka kompensacji. Laboratorium nie może zależeć od `offboarding-application`, więc test żyje
    w `portal-specs` (laboratorium publikuje klej jako test-jar) albo wejścia i wyjścia są wspólnym
    plikiem danych sprawdzanym po obu stronach. Rekomendacja: test w `portal-specs`, bo porównuje
    prawdziwy `EventsRouter` z prawdziwym klejem, bez trzeciego zapisu tych samych przypadków.
- Przerywamy, jeśli różnicy nie da się wyjaśnić. Znaczy to, że drut laboratorium rozjechał się z
  produkcyjnym, i decyzja o granicy (§9.2) wraca do właściciela.
- **Wynik 12.12: zrobiony.**
  - Punkt kontrolny (`CheckpointTest`): B na zasiewie wzorca dotrzymuje jego obietnic w 30 z 30
    komórek (15 układów × 2 kontrakty × 100 ziaren), w każdej komórce jakiś przebieg dał MARK po
    ERASE. Ten sam werdykt co `ClosureUnderEveryArrangementTest`.
  - Przypadek czerwony: nowe id faktu przy każdej dostawie daje ŁAMIE (dwie sprawy odchodzącego
    zamiast jednej).
  - Test porównawczy w `portal-specs` (`LabGlueAgreesWithTheRouterTest`, klej z test-jara
    laboratorium): 25 historii, router i klej zostawiają te same sprawy i mówią to samo. Celowo
    zepsuty limit polityki daje czerwień. Poza porównaniem, bo rekord tego nie wyrazi: pole jako
    JSON null lub złego typu, polityka niebędąca obiektem, ładunek niebędący JSON-em, nieznany typ.
    Sweeper należy do etapu 5.
  - Odtwarzalność: poprawka `PurgeUserComments.Purged` w `comments-usecase` (commit 420117f, test
    czerwony na starej kopii). Plik wyników A się nie zmienił po okablowaniu kaskady.
  - Znalezisko po drodze: kaskada odrzuca identyfikatory treści, które nie są UUID
    (`Ids.usable` w `meme-deletion`). Pierwszy zasiew laboratorium miał czytelne identyfikatory i
    kaskada po cichu nie działała; złapał to punkt kontrolny. Zasiew używa teraz UUID z nazw, jak
    `ContentIds` w `portal-specs`.
  - Porty B napisane przez laboratorium: `SagaAnnouncerOnRecords` (`markStillWaiting` zawsze
    „nie”, do etapu 5), potwierdzenia memes i comments przez outbox części, `MemeEvents` i
    `CommentEvents`. Klej: `OffboardingGlue` oraz czytanie komend i `Reserved` w `DesignB`.
  - Czas: testy laboratorium 2,0 s według surefire (zamknięcie 1,07 s, punkt kontrolny 0,76 s,
    kontrole 0,18 s).
  - Zmiany poza laboratorium: `comments-usecase` (poprawka kolejności) oraz `portal-specs` (zależność
    od test-jara laboratorium i test porównawczy). `shared` i `account-closure-2` bez zmian.

**Etap 3 — tożsamość jako piąta część, prawa P1–P3. Koniec pilotażu.** Prawdziwe
`StartAccountDeletion`, `CompletePurge` i `CompensatePurge`. `ContentPurge` dla B to adapter nad
`BeginAccountDeletion`, bo produkcyjny `AccountDeletionOrchestrator` jest pakietowy w
`security-infrastructure`. Runner ze skrzynką (`OrchestrationRunner` z `InMemoryInbox`), bo
`estate.runner` jej nie ma.
- Klej tożsamości dostaje własny punkt kontrolny, bo etap 2 grał tożsamość ręcznie. Laboratorium
  odtwarza trzy reguły produkcji i ma test na każdą: nowe losowe id faktu przy każdym ogłoszeniu
  (`OutboxClosureAnnouncer`); werdykt wykonany raz na id wiadomości przez `runOnce` ze skrzynką;
  werdykt bez id wykonany bez deduplikacji.
- Kryterium: każda komórka ma werdykt; złamania B mają prawo, układ, kontrakt i ziarno; raport jest
  odtwarzalny; koszt A i B jest policzony; trzy reguły kleju tożsamości mają zielone testy.
- Po tym etapie raport dla właściciela i decyzja o B′.
- **Wynik 12.12: zrobiony.**
  - Macierz zgodna z tabelą oczekiwań z §5. A bez zmian, P3 dotrzymane w układzie 15. B na pięciu
    częściach, w 52 z 52 układów przy obu kontraktach:
    - ŁAMIE P1: świadek to ziarno 0, collections niszczy 4 referencje, zanim konto zniknie;
    - ŁAMIE P2: konto zostaje zablokowane, treść skasowana, głosy wycofane;
    - DOTRZYMUJE P3.
  - Punkt kontrolny tożsamości (`IdentityCheckpointTest`): 52 układy × 2 kontrakty × 100 ziaren.
    Sprawdza obietnice etapu 2 i obietnice tożsamości: konto znika, usunięcie jest zakończone, jest
    jedno pożegnanie, werdykt wykonuje się raz, a jego powtórki to duplikaty.
  - Trzy reguły kleju tożsamości mają po teście; każda celowo zepsuta daje czerwień.
  - Reguła nowego id faktu w praktyce: drugi fakt dołącza do biegnącej sprawy i przekazuje jej
    nową sagę tożsamości (`FakeSagaStore.start`). Z tym samym id fakt zostałby wzięty za powtórkę i
    werdykt trafiłby do sagi już skompensowanej.
  - Kontrola P3: projekt, który usuwa konto i przywraca je po pożegnaniu, łamie tylko P3. Pusty
    przebieg to teraz taki, w którym konta ani razu nie widziano usuniętego; wcześniej liczył się
    tylko brak konta na końcu.
  - Martwa wiadomość, którą spowodowało odmawiające konto, liczy się jako wstrzyknięta awaria, a
    nie wina projektu.
  - Koszt w pliku wyników:
    - A: 4 wiadomości na 3 tematach;
    - B: 11–27 wiadomości (rozrzut z ponownych dostaw) na 7 tematach;
    - do tego scenariusze, porty, tabele i zegary spisane z kodu.
  - Raport zwija identyczne wiersze: 18 wierszy werdyktów zamiast 402.
  - Czas:
    - testy laboratorium 10,4 s według surefire, z czego macierz 7,9 s;
    - pętla razem z testem porównawczym w `portal-specs` 14,9 s.
  - Plik wyników jest identyczny w dwóch przebiegach.
  - Rozmiar: 2948 linii, 1788 bez komentarzy i pustych; `account-closure-2` ma 2041 i 1296. Próg
    z §8 był przekroczony już po etapie 2. Nadwyżkę tworzą:
    - klej przepisany zgodnie z planem (offboarding, tożsamość);
    - testy punktów kontrolnych;
    - dekorator konta, który deleguje wszystkie metody `UserRepository`.

    Kopii scenariuszy produkcji nie ma.
  - Zmiany poza laboratorium: brak.

**Etap 4 — projekt B′, cel pilotażu** (postanowione 12.12). Nowe zdania i scenariusze z §5 jako kod
laboratorium.
Koszt w tych samych jednostkach co A i B, z limitem rozmiaru z §8.
- Kryterium: B′ dotrzymuje P1–P3 w każdym układzie przy obu kontraktach albo plik podaje świadka.
- Wynik idzie do ADR. Przyjęcie B′ w produkcji zmienia ADR 0007 oraz javadoc `ContentPurge` i
  `StartAccountDeletion`, czyli `shared`.
- **Wynik 12.12: zrobiony.**
  - B′ w laboratorium (`DesignBPrime`, 264 linie, 179 bez komentarzy). Uczestnicy i przypadki
    użycia pochodzą z B. Nowe są:
    - trzy zdania: `ContentHidden`, `AccountGone`, `AccountStays`;
    - trzy scenariusze offboardingu: otwarcie, zapis potwierdzenia, decyzja;
    - dwa scenariusze tożsamości: usuń konto, zachowaj konto;
    - tabela losu konta na sprawę.
  - Dwie reguły:
    - Tożsamość odpowiada losem konta po swoim kroku. Odmowa cofa usunięcie, więc drugi krok
      (z tym samym id wiadomości) odblokowuje konto i mówi „zostało”.
    - Potwierdzenie ukrycia, które przyjdzie po znanym losie, oznacza, że część ukryła treść
      jeszcze raz (spóźnione MARK). Dostaje więc los jeszcze raz: RESTORE albo ERASE.
  - Macierz: B′ DOTRZYMUJE P1, P2 i P3 w 52 z 52 układów przy obu kontraktach. Wiersze A i B bez
    zmian.
  - Przeciw pustej zieleni (`DesignBPrimeTest`, monolit i mikroserwisy, oba kontrakty, 100 ziaren):
    - po odejściu konta treść odchodzącego znika w każdym przebiegu;
    - przy odmowie treść była ukryta i wróciła;
    - w części przebiegów spóźnione MARK ukryło treść ponownie, a druga reguła ją przywróciła;
    - bez którejkolwiek z dwóch reguł jest świadek złamania P2.
  - Koszt: 12–45 wiadomości (B: 11–27), te same 7 tematów, jedna nowa tabela. Nowe zdania i
    scenariusze są wypisane w pliku wyników.
  - Czego wynik nie pokazuje:
    - zegarów (etap 5): wyścigu z 12-minutową kompensacją tożsamości i ze sweeperem offboardingu;
    - że reguła pierwsza kończy zamknięcie przy pierwszym wyjątku, także przejściowym, więc
      użytkownik musi poprosić jeszcze raz;
    - pozostałych czterech reguł z `closing-an-account.feature`;
    - zamknięć przez administratora z polityką.
  - Czas:
    - testy laboratorium 16,8 s według surefire, z czego macierz 14,0 s;
    - pętla razem z testem porównawczym 21,3 s.
  - Plik wyników jest identyczny w dwóch przebiegach.
  - Rozmiar laboratorium: 3373 linie, 2073 bez komentarzy i pustych.
  - Zmiany poza laboratorium: brak.
  - Dalej: ADR i zmiana w `shared` (kontrakt portów) czekają na decyzję właściciela. Etapy 5 i 6
    wymagają osobnego „tak”.

**Etap 5 — czas** (osobna decyzja). `AdjustableClock` w każdym scenariuszu zależnym od czasu. Oba
sweepery (`SweepOverdueSagas`, `CompensateOverduePurges`) to scenariusze `AllOrNothing`, które
przebieg uruchamia jak każde inne zdarzenie, także jako „tyknięcie” losowane przez `AnyBroker`.
Stan „niewysłane” i pojedyncza dostawa przez własny buforujący `Broker`. Bez zmian w `shared`.
- Zegary według kodu: offboarding daje sprawie 120 s × 4 próby = 8 minut (stałe, nie
  konfiguracja), security kompensuje po 12 minutach (właściwość, da się nadpisać). Jedynym
  powiązaniem jest `SagaTimingContractTest`, który przepisuje liczbę z drugiej strony. 8 minut nie
  jest górną granicą, bo sweeper pomija sprawy, których MARK wciąż czeka w outboxie. Uczestnicy
  mają własne zegary: 90 s budżetu ponowień i 30-minutowy alarm.
- Kryterium: oba scenariusze „given up on” mają odpowiednik w macierzy; wyścig dwóch zegarów ma
  własną komórkę; reguła sweepera `markStillWaiting` jest sprawdzana (projekt bez niej wychodzi
  czerwony; dziś byłby tak samo zielony).
- **Wynik 12.12** (decyzja właściciela: produkcję odłożyć, etap 5 zrobić):
  - Zegar: `AdjustableClock` od 12:00, tyknięcie co 30 s, jak sweepery w produkcji
    (`AccountDeletionTimeouts` co 30 s, `Main.SWEEP_EVERY` 15 s). Tyknięcie to wiadomość, którą
    `AnyBroker` losuje między resztą. W każdym tyknięciu najpierw zadanie tożsamości
    (`CompensateOverduePurges`), potem sweeper projektu. Po 30 tyknięciach zegar idzie dalej, aż
    świat ucichnie: po 13. minucie i 3 minutach bez niczego poza tyknięciami. Bez tego ogona przy
    kontrakcie bez kolejności broker oddawał tyknięcia przed faktem i sprawa otwierała się w
    10. minucie, a P2 czytało stan, w którym sweeper jeszcze by zrezygnował.
  - „Niewysłane” i „część nie działa” robi `Wire` (wstrzymany post albo kopia dla grupy), bez
    własnego `Broker`. `markStillWaiting` pyta o wstrzymany MARK pod kluczem odchodzącego, jak
    `OutboxSagaAnnouncer` pyta tabelę outboxu.
  - B dostał `SweepOverdueSagas` z produkcji. B′ dostał własny sweeper nad `SweepOverdue`:
    ponowienie to MARK, a rezygnacja to los „konto zostaje” i RESTORE. Konto oddaje zegar
    tożsamości, bez nowego zdania.
  - Przebiegi w macierzy (fault jest teraz kolumną):
    - ACCOUNT_REFUSES z zegarami;
    - A_PART_IS_SILENT: collections milczy do końca, a alice zdejmuje mem, który zamknięcie już
      ukryło;
    - MARK_UNSENT: relay offboardingu stoi do 11. minuty;
    - CLOCKS_RACE: tożsamość poddaje się po 6 min, collections nie działa do 7.
    - P2 czyta się w każdym przebiegu poza NONE, gdy konto zostało; inaczej „NIE DOTYCZY”.
  - Macierz:
    - B′ DOTRZYMUJE P1–P3 w każdym przebiegu, 52 z 52 układów, oba kontrakty.
    - B łamie P2 we wszystkich czterech przebiegach z zegarem. Przy odmowie konto wraca
      odblokowane po 12 min, a treści nie ma — to świadek zgodny z produkcją. Przy milczącym
      collections ponowiona dostawa MARK po RESTORE z rezygnacji ukrywa komentarze na zawsze,
      bo potwierdzenie trafia do zamkniętej sprawy. P1 B łamie wszędzie poza A_PART_IS_SILENT.
    - A bez zmian: DOTRZYMUJE w układzie 15, w pozostałych ODMOWA.
  - Kryteria (`TimeTest`, mikroserwisy, oba kontrakty, 100 ziaren):
    - oba „given up on”: przy milczącym collections wraca tylko to, co ukryto (collections nic
      nie ukrył). Alice słyszy `NoSuchMeme`, a mem wraca. Bez RESTORE z rezygnacji w B′ oba testy
      są czerwone. Przy collections wracającym w 11. minucie ten sabotaż przechodził zielono, bo
      spóźnione potwierdzenia słyszą los jeszcze raz — stąd przebieg z milczeniem do końca;
    - wyścig zegarów ma własną komórkę (CLOCKS_RACE). B traci treść przy odblokowanym koncie,
      B′ nie łamie P2;
    - `markStillWaiting`: B nie oddaje sprawy przed wyjściem MARK, a kontrola bez tego pytania
      (`notAskingWhetherTheMarkLeft`) oddaje.
  - Plik wyników jest identyczny w dwóch przebiegach.
  - Czas, poza budżetem 15 s:
    - macierz 85,8 s;
    - pętla z testem porównawczym 98 s ściany.
    - Pomiar: przebieg z zegarem kosztuje 0,8–1,1 ms wobec 0,3 ms bez zegara. Na czas składają
      się snapshot po każdej dostawie (31%), szukanie dostawy w `AnyBroker` (22%) i otwieranie
      transakcji w atrapach (19%). Dwa ostatnie są w `shared`.
    - Ziaren nie ciąłem bez decyzji właściciela; 15 s wymagałoby kilku ziaren albo mniej układów.
    - Potem, bez cięcia dowodów: komórki macierzy liczą się równolegle (każda to osobny świat,
      odczyt w stałej kolejności, plik wyników identyczny co do bajtu). Macierz 17–19 s, testy
      laboratorium ok. 23 s według surefire, pętla z testem porównawczym 28 s ściany. Budżet 15 s
      wciąż jest przekroczony, ale o połowę, nie sześciokrotnie.
  - Do czytania: plik wyników otwiera siatka (projekt × prawo × przebieg: ✓, ✗, ·), a szczegóły
    ze świadkami są niżej. `portal-lab/README.md` prowadzi po wyniku, prawach, projektach,
    przebiegach i kodzie. Opisuje też zastrzeżenie, że `AnyBroker` dopuszcza duplikat po
    późniejszych wiadomościach klucza, czego Kafka nie robi; część świadków B od tego zależy,
    a werdykt B′ nie.
  - Rozmiar laboratorium: 3844 linie, 2798 bez komentarzy i pustych.
  - Zmiany poza laboratorium: brak.
  - Czego wynik nie pokazuje:
    - ponowień uczestników (90 s) i alarmu po 30 min;
    - rezygnacji tożsamości, gdy sprawa w offboardingu jeszcze trwa, poza CLOCKS_RACE;
    - ERASE, które się nie udaje (§7).

**Etap 6 — kolejne procesy,** każdy z własnym kryterium:
- kaskada usunięcia mema uruchomiona samodzielnie (`TakeMemeDown`): choreografia bez orkiestratora;
- dodanie komentarza pyta memes (`AddComment` → `MemeDirectory`): synchronicznie, przez
  `Estate.call` i `Link`, nad `ViewMeme`. Odmowa albo zgubiona odpowiedź `Link` ma dać „nie dało
  się zapytać”, a nie „nie ma takiego mema”, bo tak odpowiada produkcja (503, nie 404).

Z listy wypadły dwa procesy z rewizji 1. Dziura po claimie w `PublishMeme` leży w jednym
kontekście. Nazwy autorów nie mają dziś wołającego na warstwie orchestration ani niżej.

## 7. Czego laboratorium nie udowodni

- Poziomów izolacji, blokad, zakleszczeń ani konfliktów wersji w prawdziwej bazie. Atrapy tabel
  konfliktu nie zgłaszają.
- Transakcji rozproszonej: `Estate` jej odmawia, nie symuluje (§9.6).
- Semantyki partycji i rebalansu Kafki, opóźnień.
- Mapowania JSON i HTTP, zabezpieczeń, UI, wydajności.
- Magazynu obiektów. W produkcji obraz znika dopiero po commicie; to opóźnione „nic po alice nie
  zostało”, takie samo w A, B i B′.
- ERASE, które się nie udaje: w produkcji jest porzucane po 90 s i nikt go nie ponawia (sweeper
  ocenia tylko sprawy STARTED), więc treść zostaje ukryta na zawsze.
- Czasu poza zegarami z etapu 5: tożsamości (12 min), sweepera offboardingu i wstrzymanego relaya.

To zostaje testom infrastruktury, `portal-specs` i e2e.

## 8. Ryzyka

- **Fałszywa zieleń przez stan poza `Estate`.** Zasada 4.6 i dwie kontrole szczelności z etapu 1.
- **Pusta zieleń:** przebieg, który niczego nie zbadał. Zasada 4.5.
- **Drugi klej obok produkcyjnego.** Laboratorium pisze sześć skoków offboardingu i trzy reguły
  tożsamości na nowo. Pilnują ich punkty kontrolne etapów 2 i 3 z przypadkiem czerwonym i test
  porównawczy z `EventsRouter`; sam wynik zgodny z `ClosureUnderEveryArrangementTest` nie
  wystarcza.
- **Stare jary w `~/.m2`.** Zielony wynik o poprzednim protokole. Stąd jedno polecenie pętli.
- **`shared` zmienia się pod nami** (druga sesja; CI bierze głowę `shared`). Pilotaż i etap czasu
  nie zmieniają `shared`; zmiana przychodzi dopiero z przyjęciem B′ (kontrakt portu).
- **Trzeci runner.** Przyjęte świadomie: trzy warstwy, trzy pytania (§3).
- **Rozmiar.** `portal-specs` ma prawie 5000 linii Javy, których właściciel nie czyta. Kod własny
  laboratorium mierzymy po każdym etapie; gdy przekroczy rozmiar `account-closure-2` (ok. 2000
  linii), to znak, że kopiuje, zamiast składać.
- **Koszt przeszukiwania** rośnie z liczbą części: pięć to 52 układy, sześć to 203.

## 9. Decyzje do właściciela

Przed etapem 1. **Rozstrzygnięte 12.12:** właściciel przyjął wszystkie cztery rekomendacje
(„zdaję się na ciebie”).

1. **Forma: nowy moduł obok** (rekomendacja) zamiast `git mv account-closure-2`. Zmiana nazwy
   odwróciłaby zapisane werdykty z `portal/todo.md`: „Napędza TYLKO `*-domain` + `*-usecase`. […]
   To jest twarde ograniczenie” oraz „Czy `-2` ma ruszać `offboarding`? NIE”.
2. **Granica na orchestration** (rekomendacja), czyli bez `EventsRouter`; laboratorium pisze
   własne implementacje portów.
3. **`identity` jako część układów** (rekomendacja: tak).
4. **Zakres „wszystko wraca” po stronie tożsamości:** czy P2 obejmuje drugi składnik, kody
   odzyskiwania i linki z maili. Rekomendacja: tak, bez sesji. Scenariusz mówi „alice is as she
   was”, a bez tego tabela nie pokaże jedynej przewagi A po stronie tożsamości. Wtedy R jest
   czerwony, i to też jest wynik.

Później, każda przy swoim etapie:

5. **B′:** czy laboratorium pisze sagę w kolejności obietnicy. **Postanowione 12.12: tak, B′ jest
   celem pilotażu.** To jedyna implementacja `ContentPurge`, która ma dotrzymywać obietnicy w każdym
   układzie, więc nie wymusza decyzji o architekturze; A jest tańszym uproszczeniem dla monolitu.
6. **„Distributed” i 2PC:** trzeci projekt, czyli zatwierdzanie dwufazowe na atrapach, czy zapisany
   nie-cel (rekomendacja: nie w pilotażu; wymaga zmian w kicie).
7. **„Każdy scenariusz dwa razy” w `account-closure-2`** (`shared/todo.md` §9.S): polityka
   transakcji na `Estate` w miejscu. Wynik jest przewidywalny: dwa identyczne zielone przebiegi
   (rekomendacja: po pilotażu albo wcale).
8. **Polityka zamknięcia przez administratora** (przed regułą z `closing-an-account.feature:152`):
   Jackson w zakresie testowym albo własny odczyt reguły osi, sprawdzony na tych samych wejściach
   co konsumenci w memes i comments (rekomendacja: Jackson w testach; własny parser byłby trzecim
   mapowaniem).

Ten plan nie rozstrzyga pytania o jawne rodzaje scenariuszy (`AllOrNothing`, `StepByStep`,
`ReadOnly`). Rekomendacja: wrócić do niego po pilotażu, bo pilotaż pokaże, co `Estate` mówi o
zadeklarowanym rodzaju w każdym układzie.

## 10. Pierwszy krok

Etapy 1–4 po kolei, jeden po drugim (zgoda właściciela 12.12: „rób synchronicznie, jeden etap po
drugim”). Etapy 5 i 6 wymagają osobnej zgody.

## 11. Co zmieniały rewizje

### Rewizja 3, 12.12.2026: weryfikacja w kodzie

Czterech sceptyków po kolei próbowało obalić twierdzenia rewizji 2, czytając kod obu repozytoriów
(niczego nie uruchamiali, Mavena też nie): kolejność w dzisiejszej sadze, kit, projekt A i
składanie tożsamości, granica zależności i okablowanie. Wynik: 38 twierdzeń, 19 potwierdzonych,
19 częściowo, 0 obalonych, plus 17 ustaleń spoza listy.

Zmiany:

- **Teza:** kroki `specs-2` są koordynatorem, ale tylko 8 z 14 scenariuszy zaczyna się w środku
  protokołu; doszło ustalenie, że ADR 0007 i javadoc portu opisują kolejność odwrotną do
  obietnicy.
- **Kit:** pojedyncza dostawa, stan „niewysłane” i czas są osiągalne bez zmiany w `shared`, więc
  etap 5 przestał być zmianą w `shared`. Dopisano, czego broker nie zna (tematy, grupy) i jak
  dokładnie odmawia `Estate`.
- **Projekt A:** MARK i ERASE w jednej transakcji, istniejąca gałąź `awaitPortalPurge=false`
  zamiast gołego `DeleteAccount`, jawna reguła usuwania. „1 z 15” zależy od zasiewu. Zastrzeżenie o
  obrazie w magazynie obiektów było błędne: w produkcji obraz znika dopiero po commicie.
- **Projekt B:** jedna kopia wiadomości na grupę konsumentów; kaskada jest częścią B tylko po
  okablowaniu; wynik dla P2 to model bez zegara tożsamości.
- **Projekt B′:** nie złoży się z dzisiejszych portów, potrzebuje nowych zdań i scenariuszy.
- **Wzorzec R:** dotrzymuje kolejności meldunków, ale przy odmowie konta traci drugi składnik, kody
  odzyskiwania i linki.
- **Prawa:** zdefiniowane „zniszczone” i „wraca”; awaria „konto odmawia” to trwały przełącznik, nie
  hak kitu.
- **Zasady:** dowód, że przebieg coś zbadał (4.5); pełna lista konstruktorów z prywatną bazą (4.6);
  warunki odtwarzalności pliku wyników (4.7).
- **Etap 1:** sześć dublerów zamiast jednego, dwie kontrole szczelności zamiast jednej.
- **Enforcer:** lista zakazów wypisana z drzewa zależności zamiast listy dozwolonych; wzorzec
  nazwy przepuściłby `infrastructure-*` i `transactional-outbox`.
- **Okablowanie B:** wypisane porty bez implementacji i sześć skoków kleju; punkt kontrolny etapu 2
  okazał się jednostronny, więc dostał przypadek czerwony i test porównawczy z `EventsRouter`;
  etap 3 dostał punkt kontrolny kleju tożsamości.
- **Runnery:** `portal-specs` opisany dokładniej (router offboardingu nad tymi samymi atrapami, bez
  security); pętla przez reaktor portalu.
- **Decyzje:** doszły §9.4 (zakres „wszystko wraca” po stronie tożsamości) i §9.8 (polityka i
  Jackson).
- **Dokumenty sprzeczne z kodem**, których nie traktujemy jako dowodu: komentarz w
  `offboarding-domain/pom.xml` (nadrzędny pom nie ma już zależności frameworkowych), komentarz w
  `portal-specs/pom.xml` (`FakeSagaStore` jest w test-jarze `offboarding-domain`, nie
  `offboarding-usecase`), nazwa `OFFBOARDING_PURGE_TIMEOUT_SEC` w javadocach (nikt jej nie czyta).

Wyniki weryfikacji (`verification/*.md`) leżą poza repozytorium, przy notatkach sesji przeglądu.

### Rewizja 2, 10.12.2026: po dziewięciu recenzjach

- **Forma:** nowy moduł zamiast zmiany nazwy `account-closure-2`.
- **Projekty** wpięte w port `ContentPurge` zamiast własnego `AllOrNothing` laboratorium.
- **Obietnice jako prawa** zamiast „jeden plik Gherkin, projekt jako parametr”; bez tagów w
  `.feature`.
- **Oczekiwanie wobec dzisiejszej sagi:** czerwona na P1 i P2, nie „zielona w każdym układzie”.
  Dawnego kryterium 2 nie dało się spełnić.
- **Doszedł projekt B′** i jawne pytanie o 2PC.
- **Kolejność:** najpierw informacja, potem migracja. Każdy etap ma kryterium i warunek
  przerwania.
- **Poprawione fakty:** dostawa co najwyżej raz i awarie wokół commitu już są w kicie; mechanizmów
  przesuwania wiadomości jest cztery, nie dwa; `ClosureUnderEveryArrangementTest` nie może się
  przenieść, bo stoi na `offboarding-application`; atrapy tabel nie zgłaszają konfliktu wersji.
- **Usunięte:** etap „porządek”, który rozważał zniknięcie `portal-specs`; dwa procesy z etapu 4.
