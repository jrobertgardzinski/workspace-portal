package com.jrobertgardzinski.collections.domain;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;


/**
 * The stand-in the Gherkin scenarios (and portal-specs, via this module's test-jar) run
 * on, held to what the JDBC adapter promises. It used to ship inside the service jar in
 * collections-infrastructure — the one stand-in in the estate most likely to be mistaken for
 * reviewed production code, since its own javadoc had to say the running service never uses it.
 * Living here, on the test classpath next to {@link ItemErasure} and its contract, says the same
 * thing structurally instead of in a comment.
 */
class FakeCollectionRepositoryTest extends ItemErasureContractTest {

    private final FakeTransactions database = new FakeTransactions();
    private final FakeCollectionRepository store = new FakeCollectionRepository(database);

    @Override
    protected ItemErasure erasure() {
        return store;
    }

    @Override
    protected void givenSavedItem(UserId user, String collection, ItemRef ref) {
        store.add(user, collection, ref);
    }

    @Test
    @DisplayName("a save and a mark made in a transaction that rolls back are taken back with it")
    void writes_roll_back_with_the_database() {
        UserId owner = UserId.random();
        ItemRef kept = new ItemRef("meme", "kept");
        store.add(owner, "favourites", kept);

        assertThrows(IllegalStateException.class, () -> database.inTransaction(() -> {
            store.add(owner, "favourites", new ItemRef("meme", "rolled-back"));
            store.store(store.activeOf(owner).get(0).markForErasure(Instant.parse("2026-09-24T12:00:00Z")));
            throw new IllegalStateException("the transaction breaks after the write");
        }));

        assertEquals(List.of(kept), store.list(owner, "favourites"));
        assertEquals(List.of(), store.pendingOf(owner));
    }
}
