# Poligon: usuwanie w różnych architekturach

Co zostaje, gdy usunięcie konta, mema albo komentarza zawiedzie w połowie? To samo zdarzenie
puszczamy w trzech architekturach: w monolicie, w mikroserwisach i w mikroserwisach z sagą. Działają
tu prawdziwe przypadki użycia portalu na bazach w pamięci, bez Dockera, Kafki i HTTP.

## Od czego zacząć

- [`AccountDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/AccountDeletionTest.java): Anna usuwa konto.
- [`MemeDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/MemeDeletionTest.java): Anna usuwa mema, który Bob skomentował i zapisał.
- [`CommentDeletionTest`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/CommentDeletionTest.java): Anna usuwa komentarz, który Bob zapisał.

Wszystkie różnice między architekturami są w [`portal/Portal.java`](src/test/java/com/jrobertgardzinski/portal/lab/playground/deletion/portal/Portal.java).
Pakiet `bc` to po jednej klasie na kontekst.

## Uruchamianie

Z katalogu `portal`:

```bash
./mvnw -o -pl portal-lab -am test -Dtest='*DeletionTest' -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl portal-lab asciidoctor:process-asciidoc   # docs/*.adoc -> target/docs/*.html
```

## Czego tu nie ma

Wcześniejsze eksperymenty (`account-closure-2`, `specs-2`, macierz projektów z prawami P1–P3 i jej
plan) są na branchu `failed-experiments-before-architecture-decision`.
