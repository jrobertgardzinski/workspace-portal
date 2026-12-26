package com.jrobertgardzinski.offboarding.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.offboarding.domain.Observation;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SettleContent;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The router over the use cases, as the tests here and portal-specs build it, so a test says
 * only which use cases it means and where the case's words go. Every transaction is the store's
 * own, as it was before the router took scenarios: the stores the tests use commit each call
 * alone, and a test of a real transaction uses the real engine.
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

    /** The router whose scenarios say what they say through {@code announcer}. */
    public static EventsRouter over(BeginOffboarding begin, RecordConfirmation confirm,
                                    DecideByAccountFate decide, SweepOverdue sweep,
                                    SagaAnnouncer announcer, ObjectMapper mapper, Clock clock) {
        return over(begin, confirm, decide, sweep, announcer, mapper, clock, Observations.<Observation>silent());
    }

    public static EventsRouter over(BeginOffboarding begin, RecordConfirmation confirm,
                                    DecideByAccountFate decide, SweepOverdue sweep,
                                    SagaAnnouncer announcer, ObjectMapper mapper, Clock clock,
                                    Observations<Observation> observations) {
        return new EventsRouter(
                new OpenOffboarding(begin, announcer, clock),
                new RecordPurgeConfirmation(confirm, announcer, clock),
                new SettleContent(decide, announcer, clock),
                new SweepOverdueSagas(sweep, announcer, clock),
                new OrchestrationRunner(EACH_CALL_ALONE),
                mapper, observations);
    }

    /** The same router, answering every call with what the case said during it. */
    public static RecordingRouter recording(BeginOffboarding begin, RecordConfirmation confirm,
                                            DecideByAccountFate decide, SweepOverdue sweep, ObjectMapper mapper, Clock clock) {
        return recording(begin, confirm, decide, sweep, mapper, clock, Observations.<Observation>silent());
    }

    public static RecordingRouter recording(BeginOffboarding begin, RecordConfirmation confirm,
                                            DecideByAccountFate decide, SweepOverdue sweep, ObjectMapper mapper, Clock clock,
                                            Observations<Observation> observations) {
        List<SagaMessage> said = new ArrayList<>();
        SagaAnnouncer announcer = new RenderingAnnouncer(new SagaMessages(mapper), said::add);
        return new RecordingRouter(said,
                over(begin, confirm, decide, sweep, announcer, mapper, clock, observations));
    }
}
