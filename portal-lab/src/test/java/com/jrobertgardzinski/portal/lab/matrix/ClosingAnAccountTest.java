package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.orchestration.test.Estate;
import com.jrobertgardzinski.portal.lab.design.DesignA;
import com.jrobertgardzinski.portal.lab.design.DesignB;
import com.jrobertgardzinski.portal.lab.design.DesignBPrime;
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
import java.util.IntSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The pilot's matrix: every design, in every arrangement of its parts' databases, under both broker
 * contracts, a hundred seeds a cell, each law with one verdict, and what each design costs. The
 * product is the outcomes file, kept under version control: a change in any verdict turns this test
 * red until the difference has been read and approved with {@code -Dlab.approve=true}.
 *
 * <p>A broken law names the run, the seed and the command that replays that one cell.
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
            new Design(DesignA.NAME, List.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS),
                    DesignA::new, List.of(
                    "scenariusze: StartAccountDeletion; w jego transakcji MARK i ERASE w trzech częściach"
                            + " oraz BeginAccountDeletion bez czekania na portal (DeleteAccount, pożegnanie)",
                    "porty i adaptery: ContentPurge (DesignA), ClosureAnnouncer (tylko pożegnanie)",
                    "tabele: bez nowych; outbox tożsamości na pożegnanie",
                    "zegary: brak")),
            new Design(DesignB.NAME,
                    List.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS, Parts.OFFBOARDING),
                    DesignB::closing, List.of(
                    "scenariusze: StartAccountDeletion, BeginAccountDeletion z czekaniem na portal,"
                            + " OpenOffboarding, RecordPurgeConfirmation, trzech uczestników (MARK, ERASE,"
                            + " RESTORE), CompletePurge, CompensatePurge; sweepery SweepOverdueSagas i"
                            + " CompensateOverduePurges czekają na etap 5",
                    "porty i adaptery: ContentPurge (adapter nad BeginAccountDeletion), ClosureAnnouncer"
                            + " (fakt, pożegnanie, przeprosiny), SagaAnnouncer (6 metod),"
                            + " ClosureConfirmations (memes, comments); klej bez portu: EventsRouter,"
                            + " OffboardingOutcomeListener, czytniki komend u trzech uczestników,"
                            + " potwierdzenie collections w konsumencie",
                    "tabele: sagi usunięcia (tożsamość), sprawy offboardingu, skrzynka tożsamości,"
                            + " outboxy w tożsamości, offboardingu, memes i comments",
                    "zegary (etap 5): offboarding 120 s × 4 próby, tożsamość kompensuje po 12 min,"
                            + " uczestnicy 90 s ponowień i alarm po 30 min")),
            new Design(DesignBPrime.NAME,
                    List.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS, Parts.OFFBOARDING),
                    DesignBPrime::closing, List.of(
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
                    "zegary: jak w B (etap 5)")));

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
     */
    @Test
    @EnabledIfSystemProperty(named = "lab.cell", matches = ".+")
    void one_cell() {
        String[] cell = System.getProperty("lab.cell").split("/");
        Design design = DESIGNS.stream().filter(d -> d.name().equals(cell[0])).findFirst().orElseThrow();
        int arrangement = Integer.parseInt(cell[1]);
        Run.Outcome outcome = Run.of(arrangement(design, arrangement), World.Contract.valueOf(cell[2]),
                Run.Fault.valueOf(cell[3]), Long.parseLong(cell[4]), design.purge());
        System.out.println(arrangement(design, arrangement) + (outcome.refusedByEstate() ? ": ODMOWA" : ""));
        for (Snapshot snapshot : outcome.observed()) {
            System.out.println("  " + snapshot);
        }
        for (Run.Broken broken : outcome.broken()) {
            System.out.println("  " + broken.law() + " ŁAMIE: " + broken.sentence());
        }
    }

    static String outcomes() {
        List<String[]> rows = new ArrayList<>();
        StringBuilder costs = new StringBuilder();
        for (Design design : DESIGNS) {
            int arrangements = (int) Estate.everyArrangement(design.parts().toArray(String[]::new)).count();
            Cost cost = new Cost();
            for (World.Contract contract : World.Contract.values()) {
                Map<Law, Map<String, List<Integer>>> grouped = new EnumMap<>(Law.class);
                Map<Law, Map<String, String>> firstVerdict = new EnumMap<>(Law.class);
                for (int arrangement = 1; arrangement <= arrangements; arrangement++) {
                    Map<Law, String> verdicts = cell(design, arrangement, contract, cost);
                    for (Law law : Law.values()) {
                        String verdict = verdicts.get(law);
                        String same = verdict.replace(cellOf(design, arrangement), cellOf(design, 0));
                        grouped.computeIfAbsent(law, l -> new LinkedHashMap<>())
                                .computeIfAbsent(same, v -> new ArrayList<>()).add(arrangement);
                        firstVerdict.computeIfAbsent(law, l -> new LinkedHashMap<>()).putIfAbsent(same, verdict);
                    }
                }
                for (Law law : Law.values()) {
                    grouped.get(law).forEach((same, numbers) -> rows.add(new String[]{
                            design.name(), ranges(numbers),
                            numbers.size() == 1 ? arrangement(design, numbers.getFirst()).toString()
                                    : "(" + numbers.size() + " z " + arrangements + " układów)",
                            contract.toString(), law.name(), firstVerdict.get(law).get(same)}));
                }
            }
            costs.append(design.name()).append(", ").append(design.parts().size()).append(" części, ")
                    .append(arrangements).append(" układów\n");
            costs.append("  wiadomości na jedno zamknięcie: ").append(cost.messages()).append('\n');
            costs.append("  tematy: ").append(String.join(", ", cost.topics)).append('\n');
            design.cost().forEach(line -> costs.append("  ").append(line).append('\n'));
        }
        return header() + table(rows) + "\n# Koszt w ruchomych częściach produkcji\n\n" + costs;
    }

    /** What a design's runs measured: messages per closure and the topics it needed. */
    private static final class Cost {
        final IntSummaryStatistics messages = new IntSummaryStatistics();
        final TreeSet<String> topics = new TreeSet<>();

        void count(Run.Outcome outcome) {
            messages.accept(outcome.observed().getLast().messages());
            topics.addAll(outcome.topics());
        }

        String messages() {
            if (messages.getCount() == 0) {
                return "żaden przebieg nie doszedł do końca";
            }
            return (messages.getMin() == messages.getMax() ? String.valueOf(messages.getMin())
                    : messages.getMin() + "–" + messages.getMax() + " (ponowne dostawy)")
                    + ", gdy konto odchodzi i Estate nie odmawia";
        }
    }

    private static Map<Law, String> cell(Design design, int arrangement, World.Contract contract, Cost cost) {
        Map<Law, String> broken = new EnumMap<>(Law.class);
        boolean refused = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            for (Run.Fault fault : Run.Fault.values()) {
                Run.Outcome outcome = Run.of(arrangement(design, arrangement), contract, fault, seed, design.purge());
                refused |= outcome.refusedByEstate();
                if (fault == Run.Fault.NONE && !outcome.refusedByEstate()) {
                    cost.count(outcome);
                }
                for (Run.Broken law : outcome.broken()) {
                    broken.putIfAbsent(law.law(), "ŁAMIE — " + fault + ", ziarno " + seed + ": "
                            + law.sentence() + " [" + cellOf(design, arrangement) + contract.name() + "/"
                            + fault.name() + "/" + seed + "]");
                }
            }
        }
        Map<Law, String> verdicts = new EnumMap<>(Law.class);
        for (Law law : Law.values()) {
            verdicts.put(law, broken.getOrDefault(law, refused ? "ODMOWA" : "DOTRZYMUJE"));
        }
        return verdicts;
    }

    private static String cellOf(Design design, int arrangement) {
        return "-Dlab.cell=" + design.name() + "/" + arrangement + "/";
    }

    /** A fresh estate in the given arrangement of the design's parts, counted from 1 in Estate's own order. */
    static Estate arrangement(Design design, int number) {
        return Estate.everyArrangement(design.parts().toArray(String[]::new)).skip(number - 1L).findFirst().orElseThrow();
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
        header.append("# Zamknięcie konta: projekt × układ baz × kontrakt brokera × prawo.\n");
        header.append("# Plik pisze ClosingAnAccountTest. Zmiana werdyktu czerwieni test; nowy wynik\n");
        header.append("# zatwierdza -Dlab.approve=true.\n");
        header.append("#\n");
        for (Law law : Law.values()) {
            header.append("# ").append(law.name()).append("  ").append(law.rule()).append('\n');
        }
        header.append("#\n");
        header.append("# DOTRZYMUJE  w każdym z ").append(SEEDS)
                .append(" ziaren i w obu przebiegach: konto odchodzi, konto odmawia\n");
        header.append("#             (P2 tylko w drugim).\n");
        header.append("# ŁAMIE       pierwszy świadek: przebieg, ziarno, co zaszło, komórka do powtórzenia\n");
        header.append("#             (-Dtest=ClosingAnAccountTest#one_cell -Dlab.cell=...).\n");
        header.append("# ODMOWA      projekt otworzył transakcję w drugiej bazie i Estate jej odmówiło:\n");
        header.append("#             w tym układzie projektu nie da się wdrożyć.\n");
        header.append("#\n");
        header.append("# Układ: każda para klamer to jedna baza i części, które w niej leżą. Układy o tym\n");
        header.append("# samym werdykcie są zwinięte w jeden wiersz; świadek pochodzi z pierwszego z nich.\n");
        header.append('\n');
        return header.toString();
    }

    private static String table(List<String[]> rows) {
        int columns = rows.getFirst().length;
        int[] width = new int[columns];
        for (String[] row : rows) {
            for (int c = 0; c < columns - 1; c++) {
                width[c] = Math.max(width[c], row[c].length());
            }
        }
        StringBuilder table = new StringBuilder();
        for (String[] row : rows) {
            for (int c = 0; c < columns - 1; c++) {
                table.append(row[c]).append(" ".repeat(width[c] - row[c].length() + 2));
            }
            table.append(row[columns - 1]).append('\n');
        }
        return table.toString();
    }
}
