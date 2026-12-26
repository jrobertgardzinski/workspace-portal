package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.design.ContentFirstSaga;
import com.jrobertgardzinski.portal.lab.design.AccountFirstSaga;
import com.jrobertgardzinski.portal.lab.laws.Law;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 5: what the outcomes file cannot say by itself about time (plan §6). The sweeper's
 * question — has this case's MARK left yet? — is checked against a control that does not ask it;
 * both "given up on" scenarios of {@code closing-an-account.feature} are shown to happen in the
 * runs that stand for them, so their verdicts are not empty; and the race of the two clocks is
 * shown to cost B what production's {@code ContentErasedAfterCompensation} says it costs.
 */
class TimeTest {

    static final int SEEDS = 100;

    @Test
    @DisplayName("the sweeper does not give up on a case whose MARK has not left; without the question, it does")
    void the_sweeper_asks_whether_the_mark_left() {
        assertEquals(0, givenUpBeforeTheMarkLeft(ContentFirstSaga::withIdentityInPlay), "B gave up on a case nobody was told of");
        assertTrue(givenUpBeforeTheMarkLeft(ContentFirstSaga::notAskingWhetherTheMarkLeft) > 0,
                "the control never gave up on an untold case: the question was never needed");
    }

    @Test
    @DisplayName("given up on while hiding: only what was hidden comes back, under B′")
    void given_up_while_hiding() {
        List<String> wrong = new ArrayList<>();
        int givenUp = 0;
        for (Run.Outcome outcome : runs(Run.Fault.A_PART_IS_SILENT, AccountFirstSaga::closing)) {
            Snapshot last = outcome.observed().getLast();
            boolean hid = outcome.observed().stream().anyMatch(s -> s.memesHidden() > 0 && s.commentsHidden() > 0);
            boolean silentHid = outcome.observed().stream().anyMatch(s -> s.referencesHidden() > 0);
            if (last.accountExists() && hid) {
                givenUp++;
            }
            if (silentHid || !outcome.broken().isEmpty()) {
                wrong.add((silentHid ? "collections ukrył; " : "") + outcome.broken());
            }
        }
        // collections never answers, so nothing but the give-up's RESTORE brings the rest back:
        // without it this test is red
        assertEquals(List.of(), wrong);
        assertTrue(givenUp > 0, "no run gave the closure up after memes and comments had hidden");
    }

    @Test
    @DisplayName("alice takes down a meme the closure hid: she is told there is no such meme, and it comes back")
    void a_takedown_of_a_hidden_meme() {
        int tried = 0;
        for (Run.Outcome outcome : runs(Run.Fault.A_PART_IS_SILENT, AccountFirstSaga::closing)) {
            if (outcome.aliceWasTold() == null) {
                continue;
            }
            tried++;
            assertEquals("NoSuchMeme[]", outcome.aliceWasTold());
            Snapshot last = outcome.observed().getLast();
            if (last.accountExists()) {
                assertEquals(outcome.observed().getFirst().memesVisible(), last.memesVisible());
            }
        }
        assertTrue(tried > 0, "alice never got to try");
    }

    @Test
    @DisplayName("the clocks race: identity gives the account back, and B then erases the content; B′ brings it back")
    void the_clocks_race() {
        long erasedAfterTheAccountCameBack = runs(Run.Fault.CLOCKS_RACE, ContentFirstSaga::closing).stream()
                .map(outcome -> outcome.observed().getLast())
                .filter(last -> last.accountExists() && !last.accountLocked() && last.memesHeld() == 0)
                .count();
        assertTrue(erasedAfterTheAccountCameBack > 0, "the race never cost B the content");

        List<String> broken = runs(Run.Fault.CLOCKS_RACE, AccountFirstSaga::closing).stream()
                .flatMap(outcome -> outcome.broken().stream())
                .filter(law -> law.law() == Law.P2)
                .map(Run.Broken::sentence)
                .toList();
        assertEquals(List.of(), broken);
    }

    /** MARK_UNSENT runs in which a case was given up on before minute 11, when its MARK left. */
    private static long givenUpBeforeTheMarkLeft(Function<World, ContentFirstSaga> wiring) {
        long count = 0;
        for (World.Contract contract : World.Contract.values()) {
            for (long seed = 0; seed < SEEDS; seed++) {
                ContentFirstSaga[] design = {null};
                Run.of(Architecture.microservices(), contract, Run.Fault.MARK_UNSENT, seed, world -> {
                    design[0] = wiring.apply(world);
                    return design[0].purge();
                });
                count += design[0].sagas().all().stream()
                        .filter(saga -> "COMPENSATED".equals(saga.state) && saga.updatedAt.isBefore(Run.LATE))
                        .count();
            }
        }
        return count;
    }

    private static List<Run.Outcome> runs(Run.Fault fault, Function<World, ContentPurge> design) {
        List<Run.Outcome> outcomes = new ArrayList<>();
        for (World.Contract contract : World.Contract.values()) {
            for (long seed = 0; seed < SEEDS; seed++) {
                outcomes.add(Run.of(Architecture.microservices(), contract, fault, seed, design));
            }
        }
        return outcomes;
    }
}
