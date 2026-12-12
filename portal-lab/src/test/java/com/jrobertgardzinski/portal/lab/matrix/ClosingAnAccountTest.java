package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.orchestration.test.Estate;
import com.jrobertgardzinski.portal.lab.design.DesignA;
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
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The pilot's matrix: every design, in every arrangement of the four parts' databases, under both
 * broker contracts, a hundred seeds a cell, each law with one verdict. The product is the outcomes
 * file, kept under version control: a change in any verdict turns this test red until the
 * difference has been read and approved with {@code -Dlab.approve=true}.
 *
 * <p>A broken law names the run, the seed and the command that replays that one cell.
 */
class ClosingAnAccountTest {

    static final String[] PARTS = {Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS, Parts.COLLECTIONS};
    static final int SEEDS = 100;
    static final Path APPROVED = Path.of("outcomes", "closing-an-account.outcomes");

    record Design(String name, Function<World, ContentPurge> purge) {
    }

    static final List<Design> DESIGNS = List.of(
            new Design(DesignA.NAME, DesignA::new));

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
     * {@code -Dtest=ClosingAnAccountTest#one_cell -Dlab.cell=A/1/AT_LEAST_ONCE_PER_KEY/ACCOUNT_REFUSES/0}.
     */
    @Test
    @EnabledIfSystemProperty(named = "lab.cell", matches = ".+")
    void one_cell() {
        String[] cell = System.getProperty("lab.cell").split("/");
        Design design = DESIGNS.stream().filter(d -> d.name().equals(cell[0])).findFirst().orElseThrow();
        int arrangement = Integer.parseInt(cell[1]);
        Run.Outcome outcome = Run.of(arrangement(arrangement), World.Contract.valueOf(cell[2]),
                Run.Fault.valueOf(cell[3]), Long.parseLong(cell[4]), design.purge());
        System.out.println(arrangement(arrangement) + (outcome.refusedByEstate() ? ": ODMOWA" : ""));
        for (Snapshot snapshot : outcome.observed()) {
            System.out.println("  " + snapshot);
        }
        for (Run.Broken broken : outcome.broken()) {
            System.out.println("  " + broken.law() + " ŁAMIE: " + broken.sentence());
        }
    }

    static String outcomes() {
        List<String[]> rows = new ArrayList<>();
        int arrangements = (int) Estate.everyArrangement(PARTS).count();
        for (Design design : DESIGNS) {
            for (int arrangement = 1; arrangement <= arrangements; arrangement++) {
                for (World.Contract contract : World.Contract.values()) {
                    Map<Law, String> verdicts = cell(design, arrangement, contract);
                    for (Law law : Law.values()) {
                        rows.add(new String[]{design.name(), String.valueOf(arrangement),
                                arrangement(arrangement).toString(), contract.toString(), law.name(),
                                verdicts.get(law)});
                    }
                }
            }
        }
        return header() + table(rows);
    }

    private static Map<Law, String> cell(Design design, int arrangement, World.Contract contract) {
        Map<Law, String> broken = new EnumMap<>(Law.class);
        boolean refused = false;
        for (long seed = 0; seed < SEEDS; seed++) {
            for (Run.Fault fault : Run.Fault.values()) {
                Run.Outcome outcome = Run.of(arrangement(arrangement), contract, fault, seed, design.purge());
                refused |= outcome.refusedByEstate();
                for (Run.Broken law : outcome.broken()) {
                    broken.putIfAbsent(law.law(), "ŁAMIE — " + fault + ", ziarno " + seed + ": "
                            + law.sentence() + " [-Dlab.cell=" + design.name() + "/" + arrangement + "/"
                            + contract.name() + "/" + fault.name() + "/" + seed + "]");
                }
            }
        }
        Map<Law, String> verdicts = new EnumMap<>(Law.class);
        for (Law law : Law.values()) {
            verdicts.put(law, broken.getOrDefault(law, refused ? "ODMOWA" : "DOTRZYMUJE"));
        }
        return verdicts;
    }

    /** A fresh estate in the given arrangement, counted from 1 in Estate's own order. */
    static Estate arrangement(int number) {
        return Estate.everyArrangement(PARTS).skip(number - 1L).findFirst().orElseThrow();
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
        header.append("# Układ: każda para klamer to jedna baza i części, które w niej leżą.\n");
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
