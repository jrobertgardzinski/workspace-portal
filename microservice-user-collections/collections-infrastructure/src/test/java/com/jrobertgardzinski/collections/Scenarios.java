package com.jrobertgardzinski.collections;

import com.jrobertgardzinski.collections.application.CollectionService;
import com.jrobertgardzinski.collections.domain.CollectionRepository;
import com.jrobertgardzinski.collections.orchestration.ListItems;
import com.jrobertgardzinski.collections.orchestration.RemoveItem;
import com.jrobertgardzinski.collections.orchestration.SaveItem;
import com.jrobertgardzinski.orchestration.Orchestration;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.function.Supplier;

/**
 * The scenarios over an in-memory store, for the tests of the boundary: the runner they go
 * through opens no transaction, because a heap has none to open. The transaction promise each
 * scenario keeps is proven where the scenarios live (collections-orchestration), on a database
 * that breaks on request; what is tested here is what the boundary makes of their answers.
 */
public final class Scenarios {

    /** No transaction engine at all: the work runs as it is. */
    public static final Transactions NO_DATABASE = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T inReadOnlyTransaction(Supplier<T> work) {
            return work.get();
        }
    };

    public static final OrchestrationRunner RUNNER = new OrchestrationRunner(NO_DATABASE);

    private Scenarios() {
    }

    /** The service's bridge over the given store, as the composition root builds it. */
    public static CollectionService over(CollectionRepository store) {
        return new CollectionService(RUNNER, new SaveItem(store), new RemoveItem(store), new ListItems(store));
    }

    public static <I, O> O run(Orchestration<I, O> scenario, I input) {
        return RUNNER.run(scenario, input);
    }
}
