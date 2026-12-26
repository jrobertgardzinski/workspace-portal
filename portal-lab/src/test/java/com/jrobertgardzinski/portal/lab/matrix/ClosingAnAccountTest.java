package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.design.AllInOneTransaction;
import com.jrobertgardzinski.portal.lab.design.ContentFirstSaga;
import com.jrobertgardzinski.portal.lab.design.AccountFirstSaga;
import com.jrobertgardzinski.portal.lab.laws.Law;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.IntSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The pilot's matrix: every design, in every arrangement of its parts' databases, under both broker
 * contracts, a hundred seeds a cell, each law with one verdict, and what each design costs. The
 * product is the outcomes file, kept under version control: a change in any verdict turns this test
 * red until the difference has been read and approved with {@code -Dlab.approve=true}.
 *
 * <p>A broken law names the run, the seed and the command that replays that one cell. The file
 * opens with a summary — one mark per design, law and run — and the rows with their witnesses
 * follow. Cells are worked out in parallel, each in a world of its own, and read in a fixed order,
 * so the file is the same on every machine and every run.
 */
class ClosingAnAccountTest {

    static final int SEEDS = 100;
    static final Path APPROVED = Path.of("outcomes", "closing-an-account.outcomes");

    /**
     * A design, the parts it runs on, and what it costs in production's moving parts beyond what the
     * run measures (messages and topics), as read off the code it runs.
     */
    record Design(String name, List<String> parts, Function<World, ContentPurge> purge, List<String> cost) {
    }

    static final List<Design> DESIGNS = List.of(
            new Design(AllInOneTransaction.NAME, List.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS),
                    AllInOneTransaction::new, List.of(
                    "scenariusze: StartAccountDeletion; w jego transakcji MARK i ERASE w trzech częściach"
                            + " oraz BeginAccountDeletion bez czekania na portal (DeleteAccount, pożegnanie)",
                    "porty i adaptery: ContentPurge (AllInOneTransaction), ClosureAnnouncer (tylko pożegnanie)",
                    "tabele: bez nowych; outbox tożsamości na pożegnanie",
                    "zegary: brak")),
            new Design(ContentFirstSaga.NAME,
                    List.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS, Parts.OFFBOARDING),
                    ContentFirstSaga::closing, List.of(
                    "scenariusze: StartAccountDeletion, BeginAccountDeletion z czekaniem na portal,"
                            + " OpenOffboarding, RecordPurgeConfirmation, trzech uczestników (MARK, ERASE,"
                            + " RESTORE), CompletePurge, CompensatePurge, sweepery SweepOverdueSagas"
                            + " i CompensateOverduePurges",
                    "porty i adaptery: ContentPurge (adapter nad BeginAccountDeletion), ClosureAnnouncer"
                            + " (fakt, pożegnanie, przeprosiny), SagaAnnouncer (6 metod),"
                            + " ClosureConfirmations (memes, comments); klej bez portu: EventsRouter,"
                            + " OffboardingOutcomeListener, czytniki komend u trzech uczestników,"
                            + " potwierdzenie collections w konsumencie",
                    "tabele: sagi usunięcia (tożsamość), sprawy offboardingu, skrzynka tożsamości,"
                            + " outboxy w tożsamości, offboardingu, memes i comments",
                    "zegary: offboarding 120 s × 4 próby i nie ocenia sprawy, której MARK nie wyszedł;"
                            + " tożsamość oddaje konto po 12 min, nie wiedząc o offboardingu; ponowień"
                            + " uczestników (90 s) i alarmu po 30 min laboratorium nie gra")),
            new Design(AccountFirstSaga.NAME,
                    List.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS, Parts.OFFBOARDING),
                    AccountFirstSaga::closing, List.of(
                    "nowe zdania: ContentHidden (offboarding → tożsamość), AccountGone i AccountStays"
                            + " (tożsamość → offboarding); nie ma ich w ClosureMessages, ClosureAnnouncer"
                            + " ani SagaAnnouncer",
                    "scenariusze: StartAccountDeletion i BeginAccountDeletion jak w B; nowe po stronie"
                            + " offboardingu: otwarcie (bez MARK, gdy los konta znany), zapis potwierdzenia"
                            + " (ostatnie ogłasza ukrycie; spóźnione słyszy los jeszcze raz), decyzja (los"
                            + " → ERASE albo RESTORE); nowe po stronie tożsamości: usuń konto, zachowaj konto"
                            + " (gdy usunięcie odmówi); uczestnicy i przypadki użycia jak w B",
                    "porty i adaptery: jak w B, plus nowe zdania w porcie tożsamości i offboardingu",
                    "tabele: jak w B, plus los konta na sprawę w offboardingu",
                    "zegary: jak w B; sprawa, z której offboarding zrezygnował, ma los \"konto zostaje\""
                            + " (RESTORE), a konto oddaje zegar tożsamości — bez nowego zdania")));

    @Test
    @DisplayName("every design has a verdict in every arrangement, and they are the approved ones")
    void the_outcomes_are_the_approved_ones() throws IOException {
        String now = outcomes();
        if (Boolean.getBoolean("lab.approve") || !Files.exists(APPROVED)) {
            Files.createDirectories(APPROVED.getParent());
            Files.writeString(APPROVED, now);
            return;
        }
        assertEquals(Files.readString(APPROVED), now,
                "the verdicts differ from the approved file. Read the difference, decide whether it "
                        + "is all right, and re-approve with -Dlab.approve=true");
    }

    /**
     * One cell, one seed, every snapshot the laws were read on:
     * {@code -Dtest=ClosingAnAccountTest#one_cell -Dlab.cell=B/1/AT_LEAST_ONCE_PER_KEY/ACCOUNT_REFUSES/0}.
     * Prints the snapshots the laws were read on and, at the end, what alice was told if she tried
     * to take a meme down.
     */
    @Test
    @EnabledIfSystemProperty(named = "lab.cell", matches = ".+")
    void one_cell() {
        String[] cell = System.getProperty("lab.cell").split("/");
        Design design = DESIGNS.stream().filter(d -> d.name().equals(cell[0])).findFirst().orElseThrow();
        int arrangement = Integer.parseInt(cell[1]);
        Run.Outcome outcome = Run.of(arrangement(design, arrangement), World.Contract.valueOf(cell[2]),
                Run.Fault.valueOf(cell[3]), Long.parseLong(cell[4]), design.purge());
        System.out.println(arrangement(design, arrangement) + (outcome.refusedByArchitecture() ? ": ODMOWA" : ""));
        for (Snapshot snapshot : outcome.observed()) {
            System.out.println("  " + snapshot);
        }
        for (Run.Broken broken : outcome.broken()) {
            System.out.println("  " + broken.law() + " ŁAMIE: " + broken.sentence());
        }
        if (outcome.aliceWasTold() != null) {
            System.out.println("  alice usłyszała: " + outcome.aliceWasTold());
        }
    }

    static String outcomes() {
        // every cell is a world of its own, so they are worked out side by side and read in order
        List<Cell> cells = new ArrayList<>();
        for (Design design : DESIGNS) {
            for (Run.Fault fault : Run.Fault.values()) {
                for (World.Contract contract : World.Contract.values()) {
                    for (int arrangement = 1; arrangement <= arrangements(design); arrangement++) {
                        cells.add(new Cell(design, fault, contract, arrangement));
                    }
                }
            }
        }
        Map<Cell, Verdicts> verdicts = new LinkedHashMap<>();
        List<Verdicts> worked = cells.parallelStream().map(ClosingAnAccountTest::verdicts).toList();
        for (int i = 0; i < cells.size(); i++) {
            verdicts.put(cells.get(i), worked.get(i));
        }

        List<String[]> grid = new ArrayList<>();
        List<String[]> rows = new ArrayList<>();
        StringBuilder costs = new StringBuilder();
        for (Design design : DESIGNS) {
            int arrangements = arrangements(design);
            Cost cost = new Cost();
            Map<Run.Fault, Map<Law, String>> marks = new EnumMap<>(Run.Fault.class);
            for (Run.Fault fault : Run.Fault.values()) {
                // per law: the verdict with its cell taken out, and where it was given
                Map<Law, Map<String, Map<World.Contract, List<Integer>>>> where = new EnumMap<>(Law.class);
                Map<Law, Map<String, String>> first = new EnumMap<>(Law.class);
                for (World.Contract contract : World.Contract.values()) {
                    for (int arrangement = 1; arrangement <= arrangements; arrangement++) {
                        Verdicts cell = verdicts.get(new Cell(design, fault, contract, arrangement));
                        cell.messages().forEach(cost.messages::accept);
                        cost.topics.addAll(cell.topics());
                        for (Law law : Law.values()) {
                            String verdict = cell.byLaw().get(law);
                            String same = verdict.replace(cellOf(design, arrangement), cellOf(design, 0));
                            where.computeIfAbsent(law, l -> new LinkedHashMap<>())
                                    .computeIfAbsent(same, v -> new EnumMap<>(World.Contract.class))
                                    .computeIfAbsent(contract, c -> new ArrayList<>()).add(arrangement);
                            first.computeIfAbsent(law, l -> new LinkedHashMap<>()).putIfAbsent(same, verdict);
                        }
                    }
                }
                for (Law law : Law.values()) {
                    where.get(law).forEach((same, places) -> rows.add(new String[]{
                            design.name(), fault.name(), law.name(), placesOf(design, places, arrangements),
                            first.get(law).get(same)}));
                    marks.computeIfAbsent(fault, f -> new EnumMap<>(Law.class))
                            .put(law, markOf(where.get(law).keySet()));
                }
            }
            for (Law law : Law.values()) {
                List<String> row = new ArrayList<>(List.of(design.name(), law.name()));
                for (Run.Fault fault : Run.Fault.values()) {
                    row.add(marks.get(fault).get(law));
                }
                grid.add(row.toArray(String[]::new));
            }
            costs.append(design.name()).append(", ").append(design.parts().size()).append(" części, ")
                    .append(arrangements).append(" układów\n");
            costs.append("  wiadomości na jedno zamknięcie: ").append(cost.messages()).append('\n');
            costs.append("  tematy: ").append(String.join(", ", cost.topics)).append('\n');
            design.cost().forEach(line -> costs.append("  ").append(line).append('\n'));
        }
        List<String> faults = new ArrayList<>(List.of("", ""));
        for (Run.Fault fault : Run.Fault.values()) {
            faults.add(fault.name());
        }
        grid.addFirst(faults.toArray(String[]::new));
        return header()
                + "# W skrócie: ✓ dotrzymuje, ✗ łamie, · nie dotyczy — w układach, w których projekt\n"
                + "# da się wdrożyć (A tylko w jednym), przy obu kontraktach i w każdym ziarnie.\n\n"
                + table(grid, true)
                + "\n# Szczegóły: gdzie, i pierwszy świadek złamania\n\n"
                + table(rows, false)
                + "\n# Koszt w ruchomych częściach produkcji\n\n" + costs;
    }

    /** One cell of the matrix: a design, a run, a broker contract and an arrangement of databases. */
    private record Cell(Design design, Run.Fault fault, World.Contract contract, int arrangement) {
    }

    /** What a cell's seeds said, law by law, and what its runs cost when the account simply went. */
    private record Verdicts(Map<Law, String> byLaw, List<Integer> messages, Set<String> topics) {
    }

    /** A law's mark in the summary: broken anywhere, kept wherever it was asked, or never asked. */
    private static String markOf(Set<String> verdicts) {
        if (verdicts.stream().anyMatch(verdict -> verdict.startsWith("ŁAMIE"))) {
            return "✗";
        }
        if (verdicts.contains("DOTRZYMUJE")) {
            return "✓";
        }
        return verdicts.contains("NIE DOTYCZY") ? "·" : "odmowa";
    }

    private static int arrangements(Design design) {
        return (int) Architecture.everyArrangement(design.parts().toArray(String[]::new)).count();
    }

    /** "1–52, oba kontrakty", or each contract with its own arrangements, plus the layout of a lone one. */
    private static String placesOf(Design design, Map<World.Contract, List<Integer>> cells, int arrangements) {
        List<List<Integer>> distinct = cells.values().stream().distinct().toList();
        String places;
        if (cells.size() == World.Contract.values().length && distinct.size() == 1) {
            places = ranges(distinct.getFirst()) + ", oba kontrakty";
        } else {
            List<String> each = new ArrayList<>();
            cells.forEach((contract, numbers) -> each.add(ranges(numbers) + " " + contract));
            places = String.join("; ", each);
        }
        List<Integer> numbers = distinct.getFirst();
        return distinct.size() == 1 && numbers.size() == 1
                ? places + " " + arrangement(design, numbers.getFirst())
                : places + " (z " + arrangements + ")";
    }

    /** What a design's runs measured: messages per closure and the topics it needed. */
    private static final class Cost {
        final IntSummaryStatistics messages = new IntSummaryStatistics();
        final TreeSet<String> topics = new TreeSet<>();

        String messages() {
            if (messages.getCount() == 0) {
                return "żaden przebieg nie doszedł do końca";
            }
            return (messages.getMin() == messages.getMax() ? String.valueOf(messages.getMin())
                    : messages.getMin() + "–" + messages.getMax() + " (ponowne dostawy)")
                    + ", gdy konto odchodzi, czas stoi i Architecture nie odmawia";
        }
    }

    private static Verdicts verdicts(Cell cell) {
        Design design = cell.design();
        Map<Law, String> broken = new EnumMap<>(Law.class);
        Set<Law> checked = EnumSet.noneOf(Law.class);
        List<Integer> messages = new ArrayList<>();
        Set<String> topics = new TreeSet<>();
        boolean refused = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            Run.Outcome outcome = Run.of(arrangement(design, cell.arrangement()), cell.contract(), cell.fault(), seed,
                    design.purge());
            refused |= outcome.refusedByArchitecture();
            if (!outcome.refusedByArchitecture()) {
                checked.addAll(outcome.checked());
            }
            if (cell.fault() == Run.Fault.NONE && !outcome.refusedByArchitecture()) {
                messages.add(outcome.observed().getLast().messages());
                topics.addAll(outcome.topics());
            }
            for (Run.Broken law : outcome.broken()) {
                broken.putIfAbsent(law.law(), "ŁAMIE — ziarno " + seed + ": " + law.sentence() + " ["
                        + cellOf(design, cell.arrangement()) + cell.contract().name() + "/" + cell.fault().name()
                        + "/" + seed + "]");
            }
        }
        Map<Law, String> byLaw = new EnumMap<>(Law.class);
        for (Law law : Law.values()) {
            byLaw.put(law, broken.getOrDefault(law,
                    refused ? "ODMOWA" : checked.contains(law) ? "DOTRZYMUJE" : "NIE DOTYCZY"));
        }
        return new Verdicts(byLaw, messages, topics);
    }

    private static String cellOf(Design design, int arrangement) {
        return "-Dlab.cell=" + design.name() + "/" + arrangement + "/";
    }

    /** A fresh architecture in the given arrangement of the design's parts, counted from 1 in Architecture's own order. */
    static Architecture arrangement(Design design, int number) {
        return Architecture.everyArrangement(design.parts().toArray(String[]::new)).skip(number - 1L).findFirst().orElseThrow();
    }

    /** 1, 2, 3, 5 as "1–3, 5". */
    private static String ranges(List<Integer> numbers) {
        List<String> ranges = new ArrayList<>();
        int start = numbers.getFirst();
        int previous = start;
        for (int number : numbers.subList(1, numbers.size())) {
            if (number != previous + 1) {
                ranges.add(start == previous ? String.valueOf(start) : start + "–" + previous);
                start = number;
            }
            previous = number;
        }
        ranges.add(start == previous ? String.valueOf(start) : start + "–" + previous);
        return String.join(", ", ranges);
    }

    private static String header() {
        StringBuilder header = new StringBuilder();
        header.append("# Zamknięcie konta: projekt × przebieg × prawo × układ baz i kontrakt brokera.\n");
        header.append("# Plik pisze ClosingAnAccountTest. Zmiana werdyktu czerwieni test; nowy wynik\n");
        header.append("# zatwierdza -Dlab.approve=true.\n");
        header.append("#\n");
        for (Law law : Law.values()) {
            header.append("# ").append(law.name()).append("  ").append(law.rule()).append('\n');
        }
        header.append("#\n");
        header.append("# Przebiegi (kolumna druga); w każdym poza NONE biegną zegary: ").append(Run.TICKS)
                .append(" tyknięć po 30 s,\n");
        header.append("# losowanych przez broker między resztą wiadomości, a po nich dalsze, aż świat ucichnie\n");
        header.append("# (po 13. minucie i 3 minutach bez niczego poza tyknięciami):\n");
        for (Run.Fault fault : Run.Fault.values()) {
            header.append("#   ").append(fault.name()).append("  ").append(fault).append('\n');
        }
        header.append("#\n");
        header.append("# DOTRZYMUJE   w każdym z ").append(SEEDS).append(" ziaren.\n");
        header.append("# NIE DOTYCZY  prawa nie było o co pytać: P2 czyta się tylko, gdy konto zostało.\n");
        header.append("# ŁAMIE        pierwszy świadek: ziarno, co zaszło, komórka do powtórzenia\n");
        header.append("#              (-Dtest=ClosingAnAccountTest#one_cell -Dlab.cell=...).\n");
        header.append("# ODMOWA       projekt otworzył transakcję w drugiej bazie i Architecture jej odmówiło:\n");
        header.append("#              w tym układzie projektu nie da się wdrożyć.\n");
        header.append("#\n");
        header.append("# Układy są numerowane w kolejności Architecture; komórki o tym samym werdykcie są zwinięte\n");
        header.append("# w jeden wiersz, a świadek pochodzi z pierwszej z nich. Pojedynczy układ ma obok\n");
        header.append("# siebie rozkład: każda para klamer to jedna baza i części, które w niej leżą.\n");
        header.append('\n');
        return header.toString();
    }

    /** Columns padded to their widest cell; the last one ragged unless {@code everyColumn}. */
    private static String table(List<String[]> rows, boolean everyColumn) {
        int columns = rows.getFirst().length;
        int padded = everyColumn ? columns : columns - 1;
        int[] width = new int[columns];
        for (String[] row : rows) {
            for (int c = 0; c < padded; c++) {
                width[c] = Math.max(width[c], row[c].length());
            }
        }
        StringBuilder table = new StringBuilder();
        for (String[] row : rows) {
            StringBuilder line = new StringBuilder();
            for (int c = 0; c < columns; c++) {
                line.append(row[c]);
                if (c < padded) {
                    line.append(" ".repeat(width[c] - row[c].length() + 2));
                }
            }
            table.append(line.toString().stripTrailing()).append('\n');
        }
        return table.toString();
    }
}
