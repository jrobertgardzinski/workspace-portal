package com.jrobertgardzinski.portal.lab.playground;

import com.jrobertgardzinski.orchestration.test.Architecture;
import com.jrobertgardzinski.orchestration.test.Architecture.DistributedTransaction;
import com.jrobertgardzinski.portal.lab.design.AllInOneTransaction;
import com.jrobertgardzinski.portal.lab.design.ContentFirstSaga;
import com.jrobertgardzinski.portal.lab.world.RefusingAccounts.AccountDeletionRefused;
import com.jrobertgardzinski.portal.lab.world.Snapshot;
import com.jrobertgardzinski.portal.lab.world.World;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Alice deletes her account, in two architectures (monolith, microservices) and two ways: all in
 * one transaction ({@link AllInOneTransaction}) or offboarding's saga ({@link ContentFirstSaga}).
 * The use cases are the real ones, from portal and shared; only the story is here.
 */
class AccountDeletionInTheLabTest {

    @Test
    void monolith_one_transaction_deletes_everything() {
        World portal = portal(Architecture.monolith());

        portal.aliceClosesHerAccount(AllInOneTransaction::new);

        assertFalse(portal.snapshot().accountExists());
        contentIsGone(portal);
    }

    @Test
    void monolith_one_transaction_a_failure_at_the_end_takes_everything_back() {
        World portal = portal(Architecture.monolith());
        Snapshot before = portal.snapshot();
        portal.identity().accounts().refuseDeletion();

        assertThrows(AccountDeletionRefused.class, () -> portal.aliceClosesHerAccount(AllInOneTransaction::new));

        assertEquals(before, portal.snapshot());
    }

    @Test
    void microservices_one_transaction_is_refused() {
        World portal = portal(Architecture.microservices());
        Snapshot before = portal.snapshot();

        assertThrows(DistributedTransaction.class, () -> portal.aliceClosesHerAccount(AllInOneTransaction::new));

        assertEquals(before, portal.snapshot());
    }

    @Test
    void microservices_a_saga_deletes_everything_piece_by_piece() {
        World portal = portal(Architecture.microservices());

        portal.aliceClosesHerAccount(ContentFirstSaga::closing);
        assertTrue(portal.snapshot().accountExists()); // only the event has left so far
        deliverEvents(portal);

        assertFalse(portal.snapshot().accountExists());
        contentIsGone(portal);
    }

    @Test
    void microservices_a_saga_failing_at_the_end_leaves_an_account_without_content() {
        World portal = portal(Architecture.microservices());
        portal.identity().accounts().refuseDeletion();

        portal.aliceClosesHerAccount(ContentFirstSaga::closing);
        deliverEvents(portal);

        assertTrue(portal.snapshot().accountExists());
        contentIsGone(portal); // too late to roll back: every service has committed its own
    }

    private static World portal(Architecture architecture) {
        return new World(architecture, World.Contract.AT_LEAST_ONCE_PER_KEY).seeded();
    }

    private static void deliverEvents(World portal) {
        portal.wire().broker().deliverAll(0);
    }

    private static void contentIsGone(World portal) {
        Snapshot after = portal.snapshot();
        assertEquals(0, after.memesHeld());
        assertEquals(0, after.commentsHeld());
        assertEquals(0, after.referencesHeld());
    }
}
