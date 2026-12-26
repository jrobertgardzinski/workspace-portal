package com.jrobertgardzinski.memes.domain;

import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.purge.PurgeRule;

import java.util.Optional;

/**
 * An in-memory {@link PurgePolicyOverride}: the admin's dial, held in a one-row table under the key
 * the JDBC adapter's {@code settings} row has.
 *
 * <p>It rolls back with the database it is given: the dial is an {@link InMemoryTable} on it.
 *
 * <p>Public, and this module's own test-jar publishes it, because the dial is one THIRD of a rule
 * that is resolved in three places — the leaver's stated choice, then this, then the deployment
 * default — and no consumer can state that order without being able to turn it. A mock answers
 * {@code current()} with an empty {@link Optional} by default, which pins every scenario to "no
 * override is set" while looking like a choice nobody made.
 */
public class FakePurgePolicyOverride implements PurgePolicyOverride {

    private static final String KEY = "purge.memes";

    private final InMemoryTable<String, PurgeRule> inForce;

    public FakePurgePolicyOverride(FakeTransactions database) {
        this.inForce = new InMemoryTable<>(database);
    }

    public FakePurgePolicyOverride() {
        this(new FakeTransactions());
    }

    @Override
    public Optional<PurgeRule> current() {
        return inForce.find(KEY);
    }

    @Override
    public void set(PurgeRule rule, String updatedBy) {
        inForce.put(KEY, rule);
    }

    @Override
    public void clear(String clearedBy) {
        inForce.remove(KEY);
    }
}
