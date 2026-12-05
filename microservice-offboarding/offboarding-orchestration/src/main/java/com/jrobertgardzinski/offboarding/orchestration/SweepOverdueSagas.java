package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.domain.Compensated;
import com.jrobertgardzinski.offboarding.domain.Retry;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The sweeper's one tick: cases whose participants did not answer in time are charged a retry and
 * commanded again or, out of retries, given up on — the content restored and identity told; and
 * finished cases past their retention go.
 *
 * <p>One transaction for the tick. Until 2026-11-28 its three statements committed one by one, so
 * a tick that failed half-way kept what came before the failure while its caller saw only the
 * exception; now a failed tick leaves nothing and the next one does it all again.
 *
 * <p>And the words go into that same transaction. A retry is charged together with the re-command
 * it pays for: the command is committed to the outbox with the charge, which makes it as good as
 * sent. Until the same day the charge waited for the broker to accept the re-command, because a
 * re-command that never left must not spend the case's budget; a re-command that does not commit
 * does not spend it now either, and one that commits is on its way.
 */
public final class SweepOverdueSagas extends AllOrNothing<SweepOverdueSagas.Input, SweepOverdueSagas.Result> {

    private final SweepOverdue sweep;
    private final SagaAnnouncer announcer;
    private final Clock clock;

    public SweepOverdueSagas(SweepOverdue sweep, SagaAnnouncer announcer, Clock clock) {
        this.sweep = sweep;
        this.announcer = announcer;
        this.clock = clock;
    }

    /** A tick takes nothing: the clock says what is overdue. */
    public record Input() {
    }

    public sealed interface Result {

        /**
         * What the tick did: the cases it charged and commanded again, and the ones it gave up on —
         * each of those restored and its failure announced.
         */
        record Swept(List<Retry> retries, List<Compensated> compensated) implements Result {
        }
    }

    @Override
    protected Result execute(Input input) {
        // ONE reading of the clock for the whole tick: the overdue cutoff and the stamp each charge
        // leaves on its case come from the same instant, so no skew between two readings can eat
        // into the participant's budget (SagaStore#retryDelivered)
        Instant now = Instant.now(clock);
        // a case whose mark has not left the outbox is not judged yet: giving up on it would let
        // the compensation overtake the mark (SagaAnnouncer#markStillWaiting)
        SweepOverdue.Swept swept = sweep.execute(now, announcer::markStillWaiting);
        List<Retry> recommanded = new ArrayList<>();
        for (Retry retry : swept.retries()) {
            // charged first, and commanded only when the charge landed: a charge that did not land
            // is a round another sweeper has already paid for, and its re-command is already in
            // the outbox — or a case that finished in the meantime, which needs no command at all
            if (sweep.charge(retry, now)) {
                announcer.commandMark(retry.sagaId(), retry.userId(), retry.policy(), retry.initiatedBy());
                recommanded.add(retry);
            }
        }
        for (Compensated failed : swept.compensated()) {
            // the compensation FIRST, and it is what makes the verdict honest: the participants
            // only marked, so giving up can still give everything back
            announcer.commandRestore(failed.sagaId(), failed.userId());
            announcer.announcePurgeFailed(failed.sagaId(), failed.userId(), failed.email(),
                    failed.securitySagaId(), failed.confirmed());
        }
        return new Result.Swept(List.copyOf(recommanded), swept.compensated());
    }
}
