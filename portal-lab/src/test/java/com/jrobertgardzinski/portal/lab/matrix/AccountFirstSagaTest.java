package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.design.AccountFirstSaga;
import com.jrobertgardzinski.portal.lab.laws.Law;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * B′ keeps P1–P3 everywhere (the outcomes file), and that is worth something only if it is not an
 * empty green (plan §4.5). The laws do not ask that the content go once the account has gone (that
 * is one of the four rules after the pilot), nor that anything was hidden before it came back; this
 * test does. And each of B′'s two rules is needed: without either, the matrix finds a witness.
 */
class AccountFirstSagaTest {

    static final int SEEDS = 100;
    static final List<Supplier<Architecture>> ARCHITECTURES = List.of(Architecture::monolith, Architecture::microservices);

    @Test
    @DisplayName("once the account has gone, so has every bit of the leaver's content")
    void the_content_goes_after_the_account() {
        List<String> left = new ArrayList<>();
        everyRun(Run.Fault.NONE, AccountFirstSaga::closing, (where, outcome) -> {
            Snapshot last = outcome.observed().getLast();
            if (last.accountExists() || last.memesHeld() + last.commentsHeld() + last.referencesHeld() + last.ballots() > 0) {
                left.add(where + ": " + last);
            }
        });
        assertEquals(List.of(), left);
    }

    @Test
    @DisplayName("when the account refuses, the content had been hidden, and it all came back")
    void a_refusal_gives_back_what_was_hidden() {
        List<String> empty = new ArrayList<>();
        int[] hiddenAgainAfterComingBack = {0};
        everyRun(Run.Fault.ACCOUNT_REFUSES, AccountFirstSaga::closing, (where, outcome) -> {
            List<Integer> hidden = outcome.observed().stream().map(AccountFirstSagaTest::hidden).toList();
            if (hidden.stream().noneMatch(rows -> rows > 0) || !outcome.broken().isEmpty()) {
                empty.add(where + ": hidden " + hidden + ", broken " + outcome.broken());
            }
            // a MARK delivered after the RESTORE hid it again, and the second rule brought it back
            boolean wasHidden = false;
            boolean cameBack = false;
            boolean hiddenAgain = false;
            for (int rows : hidden) {
                hiddenAgain |= rows > 0 && cameBack;
                cameBack |= rows == 0 && wasHidden;
                wasHidden |= rows > 0;
            }
            if (hiddenAgain) {
                hiddenAgainAfterComingBack[0]++;
            }
        });
        assertEquals(List.of(), empty);
        assertTrue(hiddenAgainAfterComingBack[0] > 0, "no run hid the content again after it came back:"
                + " B′'s second rule was never needed");
    }

    @Test
    @DisplayName("without its second rule, a MARK that comes late leaves the content hidden for good")
    void the_second_rule_is_needed() {
        assertTrue(aWitness(AccountFirstSaga::forgettingLateHiders, Law.P2).isPresent(), "no witness in any run");
    }

    @Test
    @DisplayName("without its first rule, a refused deletion leaves the account locked and the content hidden")
    void the_first_rule_is_needed() {
        assertTrue(aWitness(AccountFirstSaga::retryingARefusal, Law.P2).isPresent(), "no witness in any run");
    }

    private interface Check {
        void on(String where, Run.Outcome outcome);
    }

    private static void everyRun(Run.Fault fault, Function<World, ContentPurge> design, Check check) {
        for (Supplier<Architecture> architecture : ARCHITECTURES) {
            for (World.Contract contract : World.Contract.values()) {
                for (long seed = 0; seed < SEEDS; seed++) {
                    Architecture arrangement = architecture.get();
                    check.on(arrangement + " " + contract + " " + seed, Run.of(arrangement, contract, fault, seed, design));
                }
            }
        }
    }

    private static Optional<String> aWitness(Function<World, ContentPurge> design, Law law) {
        List<String> witnesses = new ArrayList<>();
        everyRun(Run.Fault.ACCOUNT_REFUSES, design, (where, outcome) -> outcome.broken().stream()
                .filter(broken -> broken.law() == law)
                .forEach(broken -> witnesses.add(where + ": " + broken.sentence())));
        return witnesses.stream().findFirst();
    }

    private static int hidden(Snapshot snapshot) {
        return snapshot.memesHidden() + snapshot.commentsHidden() + snapshot.referencesHidden();
    }
}
