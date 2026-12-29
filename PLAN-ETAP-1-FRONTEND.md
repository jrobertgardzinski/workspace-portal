# Etap 1: jeden frontend i jedno wejście

Plan z 2026-12-29. Cel: frontend nie wie, czy za nim stoją mikroserwisy, czy monolit.
**Stan: zrobione 2026-12-29** na gałęziach `portal-ui` w `portal` i `shared`. Odstępstwa są na końcu.
Etap robimy na działających mikroserwisach. Monolit (etap 2) ma potem przejść te same testy.

## Wynik

- Portal ma jeden adres: `http://localhost:8000`.
- `/` to frontend, `/api/...` to backend. Frontend zna tylko ścieżki względne.
- W mikroserwisach `/api` rozdziela brama (nginx), w monolicie odpowie jeden proces.

## Trasy bramy

Brama zdejmuje `/api`. Kolejność ma znaczenie: komentarze przed memami.

| Ścieżka | Serwis |
|---|---|
| `/api/memes/{id}/comments/**` | comments |
| `/api/memes/**`, `/api/admin/purge-policy` | memes |
| `/api/collections/**` | user-collections |
| ścieżki kont, wypisane po kolei (`/register`, `/authenticate`, `/account`, `/oauth`, `/me`, ...) | security |
| cokolwiek innego | 404 |

Lista jest jawna, żeby na zewnątrz nie wyszły `/metrics`, `/health` ani `/test/mailbox`.

## Kroki

1. **`portal-ui`.** `memes-ui` wychodzi z `microservice-memes` do osobnego katalogu. Znikają
   `ui-config.js`, `UiConfigController` i adresy serwisów w `api.ts`.
2. **Brama.** Jeden kontener: pliki `portal-ui` i trasy z tabeli. Podaje frontend także wtedy, gdy memy leżą.
3. **`collections-ui` znika.** Galeria ma już ścianę ulubionych, a tamten ekran wymaga wpisania id ręcznie.
4. **CORS znika** z komentarzy i ulubionych. W security zostaje, bo korzysta z niego gra.
5. **Testy w przeglądarce** z `memes-ui/e2e` przechodzą do `portal-ui/e2e` i dostają jeden adres, `PORTAL_URL`.
6. **Reszta:** skrypty startowe, `infra-smoke.sh`, CI, k8s (jeden host zamiast czterech), diagramy C4.

## Kontrakt dla obu architektur

- Usunięcie konta: 202 znaczy „przyjęte”, a nie „zrobione”. Odmowa jest możliwa od razu.
- Po usunięciu mema jego ulubione i komentarze mogą zniknąć z opóźnieniem.
- Każda część może nie odpowiedzieć. Brakuje wtedy tylko jej na ekranie.
- Test nie zakłada, że coś zniknęło natychmiast, tylko czeka.

## Pułapki

- **Blokada logowania.** Security liczy nieudane próby na adres IP. Za bramą wszyscy mają jej adres,
  więc jeden człowiek zablokowałby cały portal. Brama musi trafić do `security.trusted-proxies`,
  a to przyjmuje tylko dokładne adresy, więc potrzebuje stałego IP. Potrzebny test.
- **Obrazki.** nginx domyślnie odrzuca pliki powyżej 1 MB, memy przyjmują do 10 MB.
- **Logowanie Google/GitHub.** Ciasteczko `state` ma ścieżkę `/oauth`, więc pod `/api/oauth/callback`
  przeglądarka go nie wyśle. Lokalnie powrót zostaje na `:8080`. Pod jedną domeną ścieżka ciasteczka
  musi być konfigurowalna.
- **Linki w mailach** potwierdzających adres prowadzą dziś na `:8083`, mają prowadzić na portal.
- **Leżący serwis.** Dziś przeglądarka widzi brak połączenia, za bramą zobaczy 502. Ekrany mają
  reagować tak samo na jedno i drugie.

## Koniec etapu

- Testy w przeglądarce przechodzą, znając tylko `PORTAL_URL` i skrzynkę Mailpit.
- W kodzie `portal-ui` nie ma adresu ani portu żadnego serwisu (pilnuje tego test).
- Zatrzymanie komentarzy albo ulubionych nie psuje galerii (test w przeglądarce, tylko dla mikroserwisów).

## Poza etapem

`security-ui` (zmiana hasła, MFA, sesje) zostaje w `shared`, bo służy też grze.

## Co wyszło inaczej

- **Zaufane adresy bramy.** Zamiast stałego IP `security.trusted-proxies` przyjmuje sieci (`10.42.0.0/16`),
  bo w k8s stałą nazwę ma tylko sieć podów. Ustawione w k8s. W compose nie: tam każda przeglądarka
  i tak przychodzi z jednego adresu mostka Dockera, tak samo jak przed zmianą.
- **Nagłówek `Origin`** brama usuwa, więc żaden serwis nie musi znać adresu portalu.
- **Diagramy C4** wymagały naprawy generatora: `shared/build_c4.py` czyta teraz pliki compose i pakty
  z trzech repozytoriów. Diagram jest odświeżony.
- **`wait-healthy.sh`** potrafił uznać za gotowy kontener, który w kółko padał. Naprawione.
- **k8s** sprawdzone tylko przez zbudowanie manifestów, nie na klastrze.
