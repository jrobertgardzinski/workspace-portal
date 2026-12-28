# Portal TODO

Backlog tego workspace'u. Cross-project rzeczy są w `../shared/todo.md`.

## Eksperymenty sprzed decyzji o architekturze

Od 2026-12-26 są na branchu `failed-experiments-before-architecture-decision`: `account-closure-2`,
`specs-2`, macierz projektów z `portal-lab` i `PLAN-LABORATORIUM.md`, razem z pełnym `todo.md`.
Na `main` został poligon `portal-lab/.../playground/deletion`.

Z tamtej pracy obowiązuje dalej:

- **Nieudane usunięcie konta przywraca wszystko** (decyzja właściciela, 2026-10-02). Treść jest
  ukryta, nie zniszczona, dopóki konto istnieje. Produkcja trzyma tę kolejność od `59e2125`
  (na `main` od 2026-12-28): tożsamość mówi, co stało się z kontem, i dopiero wtedy treść jest
  niszczona albo przywracana.
- **`collections-usecase` nie ma własnych testów.** Pokrywało go `account-closure-2`.

## PUŁAPKI (wpadliśmy, nie wpadaj drugi raz)

- **`grep -r` nie widzi zagnieżdżonych repo** (ugrep + `.gitignore`). Szukaj przez
  `find . -name "*.java" -print0 | xargs -0 grep`.
- **`git stash` w `portal/` nie rusza zagnieżdżonych repo** — `microservice-*` to osobne
  repozytoria. Zmianę trzymaną w trzech repo trzeba stashować w trzech.
- **Stare raporty surefire kłamią.** Zliczanie `**/target/surefire-reports/*.txt` złapało
  czerwony raport z 28.09 po klasie, która od tego czasu została przemianowana. Przed
  liczeniem: `find . -type d -name surefire-reports -prune -exec rm -rf {} +`.
- **`memes-ui` zatrzymuje reaktor** i zabiera ze sobą `memes-infrastructure` (potrzebuje
  jego webjara). Buduj z `-fae`, a `memes-infrastructure` dobij osobno
  (`mvn -o install -pl memes-infrastructure` w `microservice-memes`).
- **Wrapper 3.9.16 nie jest pobrany** i chce sieci. Używaj
  `/home/robert/.m2/wrapper/dists/apache-maven-3.9.9/3477a4f1/bin/mvn`.
- **Artefakty idą przez `~/.m2`** — `install` w `shared/`, potem `install` w `portal/`,
  dopiero potem suity, które czytają `test-jar`y.
