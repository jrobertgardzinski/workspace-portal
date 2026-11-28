package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.domain.Compensated;
import com.jrobertgardzinski.offboarding.domain.PendingOutcome;
import com.jrobertgardzinski.offboarding.domain.Retry;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * The sweeper's one tick: cases whose participants did not answer in time are charged a retry or,
 * out of retries, given up on; outcomes that never reached the broker are found again; finished
 * cases past their retention go.
 *
 * <p>One transaction for the tick. Until 2026-11-28 its three statements committed one by one, so
 * a tick that failed half-way kept what came before the failure while its caller saw only the
 * exception; now a failed tick leaves nothing and the next one does it all again.
 */
public final class SweepOverdueSagas extends AllOrNothing<SweepOverdueSagas.Input, SweepOverdueSagas.Result> {

    private final SweepOverdue sweep;
    private final Clock clock;

    public SweepOverdueSagas(SweepOverdue sweep, Clock clock) {
        this.sweep = sweep;
        this.clock = clock;
    }

    /** A tick takes nothing: the clock says what is overdue. */
    public record Input() {
    }

    public sealed interface Result {

        /** What the tick found, each list for the commands and announcements it calls for. */
        record Swept(List<Retry> retries, List<Compensated> compensated, List<PendingOutcome> unannounced)
                implements Result {
        }
    }

    @Override
    protected Result execute(Input input) {
        SweepOverdue.Swept swept = sweep.execute(Instant.now(clock));
        return new Result.Swept(swept.retries(), swept.compensated(), swept.unannounced());
    }
}
