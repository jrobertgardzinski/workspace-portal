# Poligon: usuwanie w różnych architekturach

Co zostaje, gdy usunięcie konta, mema albo komentarza zawiedzie w połowie? To samo zdarzenie
puszczamy w pięciu architekturach: w monolicie, w monolicie z osobnymi komentarzami,
w monolicie z osobnymi kontami i sagą, w mikroserwisach i w mikroserwisach z sagą. Działa
tu kod produkcyjny portalu na bazach w pamięci, bez Dockera, Kafki i HTTP.

Monolit z osobnymi kontami i sagą to ten, który da się zbudować: konta są wspólne dla portalu
i drugiego produktu, więc mają własną usługę i bazę.

## Od czego zacząć

- [`AccountDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/AccountDeletionTest.java): Anna usuwa konto.
  To samo z omówieniem: [`docs/account-deletion.adoc`](docs/account-deletion.adoc).
- [`MemeDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/MemeDeletionTest.java): Anna usuwa mema, który Bob skomentował i zapisał.
  To samo z omówieniem: [`docs/meme-deletion.adoc`](docs/meme-deletion.adoc).
- [`CommentDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/CommentDeletionTest.java): Anna usuwa komentarz, który Bob zapisał, sam albo razem z kontem.
  To samo z omówieniem: [`docs/comment-deletion.adoc`](docs/comment-deletion.adoc).

Wszystkie różnice między architekturami są w [`portal/Portal.java`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/portal/Portal.java).
Pakiet `bc`: `accounts` to konta, `content` to memy, komentarze i zapisane, `offboarding` prowadzi sagę.

Saga usunięcia konta to kod produkcyjny: decyzje (`offboarding-orchestration`, `security-orchestration`)
i to, co robią z treścią memy, komentarze i zapisane (`*_account-closure`). Atrapami są tylko bazy
i dostarczanie wiadomości. Własne są tu warianty bez sagi, bo w produkcji ich nie ma.

## Uruchamianie

Z katalogu `portal`:

```bash
./mvnw install -DskipTests -pl portal-lab -am   # świeże jary modułów, z których poligon korzysta
./mvnw clean verify -pl portal-lab              # testy, a po nich docs/*.adoc -> target/docs/*.html
```

Bez pierwszej komendy poligon testuje to, co ostatnio trafiło do `~/.m2`. Po zmianie w `shared` trzeba
tak samo zainstalować moduły stamtąd.

## Czego tu nie ma

Poligon psuje jedną rzecz naraz: transakcję, która się nie zatwierdza. Wiadomości dochodzą tu po
kolei, a powtarza się tylko ta, której obsługa zawiodła. Wiadomości powtórzone i poprzestawiane
sprawdza [`portal-specs`](../portal-specs) (`ClosureUnderEveryArrangementTest`, `RacesTest`),
a prawdziwe bazy, Kafkę i pocztę scenariusze w [`e2e`](../e2e).

Wcześniejsze eksperymenty (`account-closure-2`, `specs-2`, macierz projektów z prawami P1–P3 i jej
plan) są na branchu `failed-experiments-before-architecture-decision`.
