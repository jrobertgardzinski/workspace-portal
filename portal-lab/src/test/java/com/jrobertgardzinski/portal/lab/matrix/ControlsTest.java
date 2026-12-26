package com.jrobertgardzinski.portal.lab.matrix;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.portal.lab.design.AllInOneTransaction;
import com.jrobertgardzinski.portal.lab.laws.Law;
import com.jrobertgardzinski.password.domain.HashedPassword;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.portal.lab.world.Parts;
import com.jrobertgardzinski.portal.lab.world.RefusingAccounts;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.Wire;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.domain.entity.User;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What makes a green matrix mean something: each law has a design that breaks it, an empty run is
 * refused, and the world does not leak — no fake keeps rows outside the database its part was
 * given.
 */
class ControlsTest {

    private static final World.Contract ANY = World.Contract.AT_LEAST_ONCE_PER_KEY;

    @Nested
    @DisplayName("the world does not leak")
    class Leaks {

        /**
         * The content side: a part whose fakes kept their rows in a private database would let A
         * write there unrefused. Alice has rows in every part, so each part apart from identity
         * must be refused, and the refusal must leave nothing behind.
         */
        @Test
        @DisplayName("A is refused whenever a content part has a database of its own")
        void apart_from_identity_A_is_refused() {
            List<Architecture> apart = List.of(
                    Architecture.microservices(),
                    Architecture.sharing(Set.of(Parts.IDENTITY, Parts.COMMENTS, Parts.COLLECTIONS)),
                    Architecture.sharing(Set.of(Parts.IDENTITY, Parts.MEMES, Parts.COLLECTIONS)),
                    Architecture.sharing(Set.of(Parts.IDENTITY, Parts.MEMES, Parts.COMMENTS)));
            for (Architecture architecture : apart) {
                Run.Outcome outcome = Run.of(architecture, ANY, Run.Fault.NONE, 0, AllInOneTransaction::new);
                assertTrue(outcome.refusedByArchitecture(), architecture + ": A was not refused");
                assertEquals(1, outcome.observed().size(), architecture + ": the refusal left something behind");
            }
        }

        /**
         * The identity side: in one database a refused account rolls the whole closure back, so
         * sessions, the second factor, recovery codes, the mailed link and the step-up are as they
         * were, and the broker got nothing — a fake on a private database would have kept its
         * write.
         */
        @Test
        @DisplayName("in the monolith, A with a refusing account leaves identity as it was and sends nothing")
        void a_refused_account_leaves_identity_as_it_was() {
            Run.Outcome outcome = Run.of(Architecture.monolith(), ANY, Run.Fault.ACCOUNT_REFUSES, 0, AllInOneTransaction::new);

            Snapshot seeded = outcome.observed().getFirst();
            Snapshot last = outcome.observed().getLast();
            assertEquals(seeded, last);
            assertTrue(last.sessions() > 0 && last.factors() > 0 && last.recoveryCodes() > 0
                    && last.mailedLink() && last.stepUp(), "the seed has nothing to lose: " + seeded);
            assertEquals(0, last.messages());
            assertEquals(List.of(), outcome.broken());
        }
    }

    @Nested
    @DisplayName("each law can be broken")
    class Laws {

        @Test
        @DisplayName("P1: destroying and then shrugging off a refusing account")
        void p1_breaks() {
            Run.Outcome outcome = Run.of(Architecture.monolith(), ANY, Run.Fault.ACCOUNT_REFUSES, 0, DestroyingAndShrugging::new);

            assertTrue(outcome.broken().stream().anyMatch(broken -> broken.law() == Law.P1), outcome.broken().toString());
        }

        @Test
        @DisplayName("P2 alone: hiding, then shrugging off a refusing account — nothing destroyed, nothing back")
        void p2_breaks_alone() {
            Run.Outcome outcome = Run.of(Architecture.monolith(), ANY, Run.Fault.ACCOUNT_REFUSES, 0, HidingAndShrugging::new);

            assertEquals(List.of(Law.P2), outcome.broken().stream().map(Run.Broken::law).toList());
        }

        @Test
        @DisplayName("P3 alone: the account goes, and a message later it is back")
        void p3_breaks_alone() {
            Run.Outcome outcome = Run.of(Architecture.monolith(), ANY, Run.Fault.NONE, 0, DeletingAndRestoring::new);

            assertEquals(List.of(Law.P3), outcome.broken().stream().map(Run.Broken::law).toList());
        }

        @Test
        @DisplayName("a design that does nothing is not a verdict but an empty run")
        void an_empty_run_is_refused() {
            assertThrows(AssertionError.class,
                    () -> Run.of(Architecture.monolith(), ANY, Run.Fault.NONE, 0, world -> closure -> {
                    }));
        }
    }

    /** A, except that an account refusing to go is swallowed and the transaction commits. */
    static final class DestroyingAndShrugging implements ContentPurge {

        private final World world;
        private final BeginAccountDeletion deleteAtOnce;

        DestroyingAndShrugging(World world) {
            this.world = world;
            this.deleteAtOnce = world.identity().beginAccountDeletion(false);
        }

        @Override
        public void begin(AccountClosure closure) {
            UserId leaver = world.alice();
            world.memes().hide(leaver);
            world.memes().destroy(leaver);
            world.comments().hide(leaver);
            world.comments().destroy(leaver);
            world.collections().hide(leaver);
            world.collections().destroy(leaver);
            try {
                deleteAtOnce.execute(closure);
            } catch (RefusingAccounts.AccountDeletionRefused shrugged) {
                // the control: nothing is given back
            }
        }
    }

    /** Deletes the account at once and, when its goodbye is delivered, writes it back. */
    static final class DeletingAndRestoring implements ContentPurge {

        private final BeginAccountDeletion deleteAtOnce;

        DeletingAndRestoring(World world) {
            this.deleteAtOnce = world.identity().beginAccountDeletion(false);
            world.wire().consume("the control", Wire.MAIL, post -> {
                if (post.message() instanceof Message.Goodbye) {
                    world.identity().accounts().save(new User(World.ALICE, new HashedPassword("argon2:back")));
                }
            });
        }

        @Override
        public void begin(AccountClosure closure) {
            deleteAtOnce.execute(closure);
        }
    }

    /** Hides, destroys only once the account went, and gives nothing back when it did not. */
    static final class HidingAndShrugging implements ContentPurge {

        private final World world;
        private final BeginAccountDeletion deleteAtOnce;

        HidingAndShrugging(World world) {
            this.world = world;
            this.deleteAtOnce = world.identity().beginAccountDeletion(false);
        }

        @Override
        public void begin(AccountClosure closure) {
            UserId leaver = world.alice();
            world.memes().hide(leaver);
            world.comments().hide(leaver);
            world.collections().hide(leaver);
            try {
                deleteAtOnce.execute(closure);
            } catch (RefusingAccounts.AccountDeletionRefused shrugged) {
                return;
            }
            world.memes().destroy(leaver);
            world.comments().destroy(leaver);
            world.collections().destroy(leaver);
        }
    }
}
