package com.jrobertgardzinski.portal.lab.playground.deletion.bc;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

/** A process has one database. A transaction opened inside another in the same database joins it. */
public class Process {
    public final FakeTransactions database = new FakeTransactions();

    public void inTransaction(Runnable work) {
        database.inTransaction(() -> {
            work.run();
            return null;
        });
    }
}
