package com.jrobertgardzinski.offboarding.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.offboarding.domain.Observation;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.Transactions;

import java.time.Clock;
import java.util.function.Supplier;

/**
 * The router over the three use cases, as the tests here, infrastructure's and portal-specs' build
 * it: the signature the router's constructor had before it took scenarios, so a test says only
 * which use cases it means. Every transaction is the store's own, as it was then: the stores the
 * tests use commit each call alone, and a test of a real transaction uses the real engine.
 */
public final class Routers {

    /** Runs the work as it is: each store call commits on its own. */
    private static final Transactions EACH_CALL_ALONE = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T inReadOnlyTransaction(Supplier<T> work) {
            return work.get();
        }
    };

    private Routers() {
    }

    public static EventsRouter over(BeginOffboarding begin, RecordConfirmation confirm, SweepOverdue sweep,
                                    ObjectMapper mapper, Clock clock) {
        return over(begin, confirm, sweep, mapper, clock, Observations.<Observation>silent());
    }

    public static EventsRouter over(BeginOffboarding begin, RecordConfirmation confirm, SweepOverdue sweep,
                                    ObjectMapper mapper, Clock clock, Observations<Observation> observations) {
        return new EventsRouter(
                new OpenOffboarding(begin, clock),
                new RecordPurgeConfirmation(confirm, clock),
                new SweepOverdueSagas(sweep, clock),
                new OrchestrationRunner(EACH_CALL_ALONE),
                mapper, clock, observations);
    }
}
