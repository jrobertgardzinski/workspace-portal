# TODO — microservice-offboarding

Only open items. History = git log.

- **Kompensacja sagi (ADR 0007) — WDROŻONE 2026-08-08.** Orkiestrator wysyła trzy komendy:
  `PURGE_USER_CONTENT` (oznaczenie, odwracalne), `ERASE_USER_CONTENT` (domknięcie, kasuje) i
  `RESTORE_USER_CONTENT` (kompensacja). Otwarte po tej zmianie:
  - ~~`microservice-user-collections` nie jest uczestnikiem dwufazowym~~ — ZROBIONE tego samego
    dnia: wszyscy trzej uczestnicy oznaczają, domykają i kompensują tak samo.
  - (opc.) licznik komend domknięcia/kompensacji w `/metrics` — dziś widać tylko `compensated`.

- **Testy transakcji w samej warstwie orchestration — 2026-12-03** (właściciel: „to miała być
  warstwa pod application”, a o `ScenarioRulesTest`: „3 testy?!”). Każdy z trzech scenariuszy
  przechodzi kontrakt `AllOrNothingContract` z kernela: `OpenOffboardingContractTest`,
  `RecordPurgeConfirmationContractTest`, `SweepOverdueSagasContractTest`, wspólny świat w
  `SagaWorld` (tabela sagi i outbox w jednym `FakeTransactions`). Moduł ma 9 testów zamiast 3.
  Stoją na robocie z 28.11 niżej (konstruktory z `SagaAnnouncer`), więc poszły do repozytorium
  razem z nią, 2026-12-05. Mutacja kontraktu dowiedziona w security
  (`RequestPasswordResetContractTest`, shared `643b9603`).

- **Prawdziwy outbox zamiast ręcznego w `KafkaLoop` — 2026-11-28** (reguła właściciela: obietnica
  w `application` i niżej, `infrastructure` tylko dowozi). Wszystko, co saga mówi, idzie przez port
  `SagaAnnouncer` (usecase) w transakcji scenariusza do `offboarding_outbox` (V2, kernelowy
  `transactional-outbox`); retry jest liczony w tej samej transakcji co jego re-komenda. Otwarte:
  - ~~DO DECYZJI~~ **ZROBIONE 2026-12-05 według rekomendacji** (właściciel: „Najpierw napraw wg
    rekomendacji”) — rozjazd znaleziony przez `portal-specs` (races, `a-sweep-that-fails`, prawo
    „the case is closed and nothing is still reserved”): re-komenda MARK zapisana i zaliczona,
    proces pada przed wysłaniem, kolejny sweep rezygnował (RESTORE + PURGE_FAILED szły od razu),
    a dopiero potem relay wysyłał zaległy MARK, więc uczestnicy znów ukrywali treść po werdykcie.
    Teraz sweep nie ocenia sprawy, której MARK czeka w outboxie: ani jej nie ponawia (budżet nie
    idzie na ciszę, która nie jest ciszą), ani z niej nie rezygnuje; zostaje STARTED i
    przeterminowana, następny tick pyta znowu. Kształt: `SagaAnnouncer.markStillWaiting(sagaId,
    userId)` (JDBC: niewysłany wiersz `PURGE_USER_CONTENT` z kluczem `SagaMessages.keyOf`;
    `RenderingAnnouncer`: domyślnie nic nie czeka, bo lista i `InMemoryOutbox` wysyłają przy
    commicie; races: `UnitsOfWork.holdsUnsent`) i `SagaStore.sweepOverdue(…, Unasked)`, kontrakt w
    `SagaStoreContractTest`, scenariusz w `SweepOverdueSagasTest`. `a-sweep-that-fails` ma dwa
    nowe stany końcowe tego samego rodzaju co B (sprawa otwarta, identity nic nie usłyszało, bo
    ziarnu skończyły się tiki zegara przed wysyłką relayu), zatwierdzone.
    Cena do wiadomości: MARK zatruty (broker odrzuca go bez końca) trzyma sprawę otwartą na
    zawsze; wtedy werdykt daje siatka bezpieczeństwa security (`worstCaseDecision`). Przed 28.11
    liczenie retry po dostarczeniu miało tę samą cechę.
  - Kolumna `offboarding_sagas.outcome_announced` nie jest już ani pisana, ani czytana. Do usunięcia
    osobną migracją, kiedy zapadnie decyzja — celowo nie „przy okazji”.
  - Przed wdrożeniem na bazę z historią: sagi zakończone, a nieogłoszone przed zmianą
    (`state IN ('COMPLETED','COMPENSATED') AND outcome_announced = FALSE`) nie zostaną już
    ogłoszone (ścieżki re-announce w sweeperze nie ma), a retencja usunie je po 30 dniach bez
    względu na flagę. Dev: odtworzyć bazę; gdzie indziej sprawdzić zapytaniem, że takich nie ma.
  - Kernel: `shared/transactional-outbox/README.md` („What this is deliberately not”) mówi, że flaga
    na wierszu sagi (`outcome_announced`) to nie przypadek na outbox — offboarding jest teraz
    trzecim użytkownikiem biblioteki; zdanie do poprawienia tam (tu nieruszane).
- (opc.) metryki domenowe: licznik sag STARTED/COMPLETED/COMPENSATED w /metrics.
- (opc.) trace: outcome'y sweepera nie niosą traceparent (sweep nie ma rodzica) — do przemyślenia,
  czy łączyć je z trace'em żądania przez zapamiętany traceparent w wierszu sagi (jak V16 w security).
