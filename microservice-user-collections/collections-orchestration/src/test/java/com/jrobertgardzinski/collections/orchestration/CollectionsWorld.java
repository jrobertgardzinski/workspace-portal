package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.collections.domain.FakeCollectionRepository;
import com.jrobertgardzinski.collections.domain.ItemRef;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.util.List;

import static com.jrobertgardzinski.collections.domain.TestUsers.u;

/**
 * This service's database, in memory: the store keeps its rows in tables of ONE engine, so a
 * rollback takes all of them back together — the world the {@code AllOrNothing} contracts break
 * on request. {@link #ALICE} has {@link #SAVED} in her {@value #FAVOURITES} before any test begins.
 */
final class CollectionsWorld {

    static final String FAVOURITES = "favourites";
    static final UserId ALICE = u("alice");
    static final ItemRef SAVED = new ItemRef("meme", "42");
    static final ItemRef UNSAVED = new ItemRef("comment", "7");

    final FakeTransactions database = new FakeTransactions();
    final FakeCollectionRepository store = new FakeCollectionRepository(database);

    CollectionsWorld() {
        database.inTransaction(() -> store.add(ALICE, FAVOURITES, SAVED));
    }

    /** Everything a scenario of this service can change, as values that compare. */
    Object state() {
        return List.of(store.list(ALICE, FAVOURITES), store.marks());
    }
}
