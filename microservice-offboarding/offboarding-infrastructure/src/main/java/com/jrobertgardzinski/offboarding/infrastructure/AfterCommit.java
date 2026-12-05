package com.jrobertgardzinski.offboarding.infrastructure;

import com.jrobertgardzinski.orchestration.transaction.Transactions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The transaction engine with one thing added: work that may only happen once the transaction has
 * COMMITTED — what Spring calls a transaction synchronisation, and what Helidon SE and the kernel's
 * plain-JDBC engine do not have.
 *
 * <p>It exists for the outbox's first attempt. A row written inside the scenario's transaction must
 * not be handed to the producer before that transaction commits: a send that a rollback then
 * un-announces is the one failure the outbox exists to make impossible. And it must not be handed
 * over from inside a transaction the runner may still retry either — each attempt after a lost race
 * is a fresh transaction, and only the one that committed has rows behind its words. So the action
 * is parked on the attempt that registered it and runs only when THAT attempt returned from the
 * engine, which is to say committed; an attempt that throws forgets it.
 *
 * <p>Outside any transaction an action runs at once: there is nothing to wait for. A call nested in
 * an open transaction joins it, as the engine's own nesting does, and its actions wait for the
 * outermost commit.
 */
final class AfterCommit implements Transactions {

    private static final Logger LOG = LoggerFactory.getLogger(AfterCommit.class);

    private final Transactions engine;
    /** The actions the transaction open on this thread will run once it commits; null outside one. */
    private final ThreadLocal<List<Runnable>> parked = new ThreadLocal<>();

    AfterCommit(Transactions engine) {
        this.engine = engine;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return around(() -> engine.inTransaction(work));
    }

    @Override
    public <T> T inReadOnlyTransaction(Supplier<T> work) {
        return around(() -> engine.inReadOnlyTransaction(work));
    }

    /**
     * Runs {@code action} once the transaction open on this thread has committed, and never if it
     * rolls back; at once when no transaction is open.
     */
    void whenCommitted(Runnable action) {
        List<Runnable> waiting = parked.get();
        if (waiting == null) {
            action.run();
        } else {
            waiting.add(action);
        }
    }

    private <T> T around(Supplier<T> transaction) {
        if (parked.get() != null) {
            return transaction.get();   // joins: the outermost commit is the one that counts
        }
        List<Runnable> waiting = new ArrayList<>();
        parked.set(waiting);
        T answer;
        try {
            answer = transaction.get();
        } finally {
            parked.remove();
        }
        // reached only when the engine returned, and the engine returns only after a commit
        for (Runnable action : waiting) {
            try {
                action.run();
            } catch (RuntimeException afterTheFact) {
                // the transaction committed and its answer stands; an action that fails after it
                // must not turn a committed scenario into a failed one (and a redelivery of a
                // record whose work is done)
                LOG.warn("an action after a committed transaction failed; the commit stands", afterTheFact);
            }
        }
        return answer;
    }
}
