# Poligon: usuwanie w różnych architekturach

Co zostaje, gdy usunięcie konta, mema albo komentarza zawiedzie w połowie? To samo zdarzenie
puszczamy w czterech architekturach: w monolicie, w monolicie z osobnymi komentarzami,
w mikroserwisach i w mikroserwisach z sagą. Działają
tu prawdziwe przypadki użycia portalu na bazach w pamięci, bez Dockera, Kafki i HTTP.

## Od czego zacząć

- [`AccountDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/AccountDeletionTest.java): Anna usuwa konto.
- [`MemeDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/MemeDeletionTest.java): Anna usuwa mema, który Bob skomentował i zapisał.
- [`CommentDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/CommentDeletionTest.java): Anna usuwa komentarz, który Bob zapisał.

Wszystkie różnice między architekturami są w [`portal/Portal.java`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/portal/Portal.java).
Pakiet `bc` to po jednej klasie na kontekst.

Sagą usunięcia konta kieruje kod produkcyjny: scenariusze z `offboarding-orchestration`
i `security-orchestration`. Poligon tylko dostarcza im wiadomości.

## Uruchamianie

Z katalogu `portal-lab`:

```bash
../mvnw clean install   # testy, a po nich docs/*.adoc -> target/docs/*.html
```

Gdy zmieniło się coś w innych modułach, z katalogu `portal`: `./mvnw clean install -pl portal-lab -am`.

## Czego tu nie ma

Wcześniejsze eksperymenty (`account-closure-2`, `specs-2`, macierz projektów z prawami P1–P3 i jej
plan) są na branchu `failed-experiments-before-architecture-decision`.
