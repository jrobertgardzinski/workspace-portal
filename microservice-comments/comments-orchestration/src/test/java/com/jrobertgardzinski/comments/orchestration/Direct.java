package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.orchestration.Orchestration;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.function.Supplier;

/**
 * Runs a scenario the way the service does — through the runner — on an engine with no
 * transactions at all: every unit of work simply runs. For the tests that are about what a scenario
 * DECIDES, not about what it commits; those extend the contracts on a database that breaks on
 * request. Thread-safe, unlike that database, so the race tests can use it.
 */
final class Direct {

    static final Transactions TRANSACTIONS = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T inReadOnlyTransaction(Supplier<T> work) {
            return work.get();
        }
    };

    private static final OrchestrationRunner RUNNER = new OrchestrationRunner(TRANSACTIONS);

    private Direct() {
    }

    static <I, O> O run(Orchestration<I, O> scenario, I input) {
        return RUNNER.run(scenario, input);
    }
}
