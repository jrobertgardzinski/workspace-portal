package com.jrobertgardzinski.offboarding.usecase;

import com.jrobertgardzinski.offboarding.domain.SagaStore;
import com.jrobertgardzinski.offboarding.domain.Compensated;
import com.jrobertgardzinski.offboarding.domain.Retry;
import com.jrobertgardzinski.offboarding.domain.SweepResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The sweeper's whole pass, two duties in one sweep. (1) The timeout path with a second wind:
 * an overdue saga is re-commanded up to {@code maxRetries} times — the participants are
 * idempotent, so retrying is free — and only then compensated, for the caller to announce the
 * failure. {@code purgeTimeout} is the silence allowed since the participant was last ASKED (the
 * store measures it from the last charged re-command, see {@link SagaStore#sweepOverdue}), so the
 * whole case may take {@code purgeTimeout x (maxRetries + 1)} before the failure is announced —
 * long enough that every re-command's own retry budget at the participant has expired first.
 * A retry counts once the caller has charged it ({@link #charge}), in the same transaction as the
 * re-command it pays for: a pass that does not commit has sent nothing and spent nothing.
 * (2) PII retention: finished sagas older than {@code retention} are deleted outright. Sweeping
 * twice moves nothing twice.
 *
 * <p>There used to be a third duty between those two: finding the finished sagas whose outcome
 * had never been marked announced and handing them back for re-publication. Every outcome now
 * leaves through an outbox written in the transaction that finished the saga, so none can be owed.
 */
public class SweepOverdue {

    // The house numbers. Not defaults in the configurable sense: nothing in the estate overrides
    // any of them from the environment any more, and the comment in Main says why.

    /**
     * How long a participant may stay silent after it was ASKED — measured from the last command
     * the saga sent it, never from the saga's birth.
     *
     * <p>This number and {@link #DEFAULT_MAX_RETRIES} are HALF OF A CONTRACT WITH SECURITY, which
     * is why they live together and why {@link #worstCaseDecision()} exists: the whole case takes
     * at most timeout x (retries + 1), and security's own safety net must stay ABOVE that, or the
     * account comes back before its content is gone. That is not hypothetical — measured on the
     * live stack on 2026-08-08, security gave up at ~5 minutes while the portal was still working
     * and finished at ~8. Nobody decided that; it was the sum of two timeouts nobody read together.
     *
     * <p>Neither is settable from the environment, deliberately. A value that may not be tuned
     * without re-deriving somebody else's is not configuration: exposing it as a dial invites
     * exactly the drift above, and a knob nothing sets is machinery guarding a door nobody opens.
     * Changing it means a new image, which this service is built to survive — stateless, saga
     * state in Postgres, idempotent, offsets at the broker, so a redeploy delays deletions rather
     * than losing them.
     */
    public static final Duration DEFAULT_PURGE_TIMEOUT = Duration.ofSeconds(120);

    public static final int DEFAULT_MAX_RETRIES = 3;
    public static final Duration DEFAULT_RETENTION = Duration.ofDays(30);

    /** Everything one pass decided: the candidates to re-command, and the failures to announce. */
    public record Swept(List<Retry> retries, List<Compensated> compensated) {
    }

    private final SagaStore sagas;
    private final Duration purgeTimeout;
    private final int maxRetries;
    private final Duration retention;

    /**
     * The longest a case can take before the failure is announced: every command gets the full
     * timeout, and there are retries + 1 of them. The number security must outlast.
     */
    public static Duration worstCaseDecision() {
        return DEFAULT_PURGE_TIMEOUT.multipliedBy(DEFAULT_MAX_RETRIES + 1L);
    }

    public SweepOverdue(SagaStore sagas, Duration purgeTimeout) {
        this(sagas, purgeTimeout, DEFAULT_MAX_RETRIES, DEFAULT_RETENTION);
    }

    public SweepOverdue(SagaStore sagas, Duration purgeTimeout, int maxRetries, Duration retention) {
        this.sagas = sagas;
        this.purgeTimeout = purgeTimeout;
        this.maxRetries = maxRetries;
        this.retention = retention;
    }

    public Swept execute(Instant now) {
        return execute(now, SagaStore.Unasked.NOBODY);
    }

    /**
     * The same pass, leaving alone every case whose participants have not been asked yet: its mark
     * is still waiting to leave, so it is neither re-commanded nor given up on until it has.
     */
    public Swept execute(Instant now, SagaStore.Unasked unasked) {
        SweepResult overdue = sagas.sweepOverdue(now.minus(purgeTimeout), maxRetries, now, unasked);
        sagas.deleteFinishedBefore(now.minus(retention));
        return new Swept(overdue.retries(), overdue.compensated());
    }

    /**
     * Charges one candidate's retry for the round the sweep offered it at, and restarts its
     * participant's clock at {@code now} — the same instant the pass derived its cutoff from.
     * The caller re-commands only what this charged: false means another sweeper already paid
     * for this round (and its re-command is already on its way) or the case finished meanwhile.
     */
    public boolean charge(Retry retry, Instant now) {
        return sagas.retryDelivered(retry.sagaId(), retry.retriesSoFar(), now);
    }
}
