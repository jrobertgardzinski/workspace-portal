package com.jrobertgardzinski.collections.orchestration;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import org.junit.jupiter.api.Nested;

import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.ALICE;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.FAVOURITES;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.SAVED;
import static com.jrobertgardzinski.collections.orchestration.CollectionsWorld.UNSAVED;

/**
 * Every write of this service is all or nothing: broken just before its commit it leaves the
 * user's collections as they were; run cleanly it commits once. One world per test, built fresh
 * by JUnit.
 */
class AllOrNothingScenariosContractTest {

    private abstract static class OnCollectionsWorld<I, O> extends AllOrNothingContract<I, O> {

        final CollectionsWorld world = new CollectionsWorld();

        @Override
        protected FakeTransactions transactions() {
            return world.database;
        }

        @Override
        protected Object state() {
            return world.state();
        }
    }

    /** A reference not yet there is saved, or not at all. */
    @Nested
    class SaveItemContractTest extends OnCollectionsWorld<SaveItem.Input, SaveItem.Result> {

        @Override
        protected AllOrNothing<SaveItem.Input, SaveItem.Result> orchestration() {
            return new SaveItem(world.store);
        }

        @Override
        protected SaveItem.Input input() {
            return new SaveItem.Input(ALICE, FAVOURITES, UNSAVED.itemType(), UNSAVED.itemId());
        }
    }

    /** A saved reference is removed, or stays. */
    @Nested
    class RemoveItemContractTest extends OnCollectionsWorld<RemoveItem.Input, RemoveItem.Result> {

        @Override
        protected AllOrNothing<RemoveItem.Input, RemoveItem.Result> orchestration() {
            return new RemoveItem(world.store);
        }

        @Override
        protected RemoveItem.Input input() {
            return new RemoveItem.Input(ALICE, FAVOURITES, SAVED.itemType(), SAVED.itemId());
        }
    }
}
