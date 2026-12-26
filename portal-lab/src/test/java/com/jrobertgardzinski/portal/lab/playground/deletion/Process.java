package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.orchestration.test.FakeTransactions;

/** A process has one database. A transaction opened inside another in the same database joins it. */
class Process {
    final FakeTransactions database = new FakeTransactions();

    void inTransaction(Runnable work) {
        database.inTransaction(() -> {
            work.run();
            return null;
        });
    }
}
