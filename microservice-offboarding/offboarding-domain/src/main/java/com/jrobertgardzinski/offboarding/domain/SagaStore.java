package com.jrobertgardzinski.offboarding.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Persistence of the portal-side account-deletion saga: STARTED when security announces the
 * deletion fact; one confirmation per content participant; COMPLETED the moment the LAST required
 * participant confirmed; COMPENSATED when confirmations never came despite the sweeper's retries.
 * The required set is the caller's CONFIGURATION — the store records confirmations by name and
 * never hardcodes who participates. Transitions are idempotent — at-least-once delivery makes
 * duplicates a fact of life — and the STARTED→COMPLETED update is the once-latch: exactly one
 * call learns it completed.
 *
 * <p>What the saga SAYS is not this port's business. Until 2026-11-28 it was half of it: finishing
 * a saga did not mean its outcome had reached the broker, so the store kept a mini-outbox flag
 * ({@code outcome_announced}) that the transport set after a proven publish, and the sweeper asked
 * the store for whatever was still owed. Every word the saga says now goes into a real outbox in
 * the SAME transaction as the change it announces ({@code SagaAnnouncer}, in offboarding-usecase),
 * so a finished saga cannot owe an announcement any more and there is nothing left to ask here.
 */
public interface SagaStore {

    /**
     * Start a saga for this opening — or return the saga this exact fact already opened (a replayed
     * fact, even after completion), or the one already running for the email (a second request
     * racing the first). Only a genuinely new fact for an email with no running saga starts fresh.
     * {@code policy} is the leaver's choices off the fact, an opaque JSON object stored verbatim
     * (or null) — persisted so the sweeper's re-command can repeat them ({@link Retry#policy});
     * a fact that merely joins an existing saga does not overwrite what the opening fact chose.
     * Security's handle is the one exception: a joining fact comes from a NEWER security saga (the
     * previous one must have finished for security to ask again), and that newer saga is the one
     * waiting for the verdict — so the handle is adopted while the policy and participants stay
     * the opening fact's.
     */
    UUID start(Opening opening, Instant at);

    /** Start with the pre-Opening spelling: no security handle, no recorded participant set. */
    default UUID start(UUID factId, String email, String policy, Instant at) {
        return start(new Opening(factId, email, policy, null, null), at);
    }

    /** Start without policy choices — the pre-policy spelling, kept for callers and tests. */
    default UUID start(UUID factId, String email, Instant at) {
        return start(factId, email, (String) null, at);
    }

    /** Test seeding: a saga that knows its leaver's id. */
    default UUID start(UUID factId, String email, UUID userId, Instant at) {
        return start(new Opening(factId, email, null, null, null, null, userId), at);
    }

    /**
     * Record one participant's confirmation. Fresh confirmations echo the saga id the command
     * carried — that is the precise address; without one (old producers) the running saga of
     * {@code userId} is the fallback. A confirmation with no saga to land on is a stray: it
     * records nothing and returns {@link Optional#empty()}. {@code required} is the caller's
     * CONFIGURATION, used only for sagas that recorded no participant set of their own
     * ({@link Opening#participants}); a saga that recorded one is judged against THAT set, so
     * re-configuring the participants can never change the completeness criterion of a case
     * already under way.
     */
    Optional<Recorded> confirm(UUID userId, UUID sagaId, String participant, Set<String> required,
                               Instant at);

    /**
     * STARTED straight to COMPLETED for the saga NAMED — the case with nobody to wait for; true
     * only for the call that did it.
     *
     * <p>It takes the saga id and not the address, because an address is a person and a person can
     * ask twice. Addressed by email this settled whatever saga happened to be RUNNING for that
     * account, which is not the same case at all: a replayed fact whose own saga finished long ago
     * would force-complete the deletion running for that person now.
     *
     * <p>And the named saga's own quorum has the last word: a saga that recorded participants
     * (V6) is never completed here, whatever the caller's configuration says now. Zero
     * participants is the CALLER's present state, while the quorum on the row is what this case
     * opened with — completing across that difference is precisely the re-configuration V6 exists
     * to keep out of cases already under way, and it would announce the portal purged with no
     * confirmation on file. A row that recorded nothing (NULL — opened before V6) still defers to
     * the caller, exactly as it does for {@link #confirm}.
     */
    boolean complete(UUID sagaId, Instant at);

    /**
     * Writes down what became of the account, once per case: the first word on it stays. Answers
     * with the case only for the call that decided it, and only for a COMPLETED case — one whose
     * content is hidden and which waits for exactly this word.
     *
     * <p>Until then the case still holds its address, so a second request of the same person joins
     * it instead of opening a case whose hidden content the first one's outcome would give back.
     */
    Optional<Decided> decide(UUID sagaId, AccountFate fate, Instant at);

    /**
     * The case with the fate already known, or empty while nobody knows it. A sweep that gives up
     * decides STAYS. Empty too when the same leaver has another case open: their hidden content is
     * that case's now, and what followed from this one must not be commanded again over it.
     */
    Optional<Decided> decided(UUID sagaId);

    /**
     * STARTED and UNTOUCHED since before the cutoff: re-command while retries remain, COMPENSATED
     * only once they are exhausted. "Untouched" is the whole point of the arithmetic: the clock
     * runs from the LAST delivered re-command ({@link #retryDelivered} moves it), not from the
     * saga's birth. Measured from birth, a saga past the deadline came back as a candidate on
     * EVERY pass — three retries in three sweep intervals (45s at a 15s cadence) — and the
     * verdict went out while the participant still had a live retry budget for the re-command it
     * had just been sent: the purge then ran AFTER the failure was announced, leaving the leaver
     * with an account, an apology, and no content.
     *
     * <p>Returning a {@link Retry} does NOT touch the counter — the attempt is charged by
     * {@link #retryDelivered}, which the caller makes in the same transaction as the re-command
     * itself. A sweep that does not commit has therefore charged nothing, and the next one hands
     * back the same candidates. Sweeping twice moves nothing twice.
     *
     * <p>A case whose participants have not been ASKED yet ({@code unasked}) is neither: not
     * re-commanded, not given up on. Its mark is committed and still waiting to leave the outbox,
     * so the participant's silence is not silence yet, and the case stays STARTED and overdue for
     * the next pass to ask about again. Without that, a sweep could give up on a case whose
     * re-command a dead process had left in the outbox: the compensation went out at once, the
     * stranded mark after it, and the participants hid the content again after the portal had
     * told identity it failed (races, {@code a-sweep-that-fails}, 2026-12-05).
     */
    SweepResult sweepOverdue(Instant cutoff, int maxRetries, Instant at, Unasked unasked);

    /** The same, for a caller with no outbox to ask: every case has been asked. */
    default SweepResult sweepOverdue(Instant cutoff, int maxRetries, Instant at) {
        return sweepOverdue(cutoff, maxRetries, at, Unasked.NOBODY);
    }

    /**
     * Whether a case's mark is committed and still waiting to leave, so its participants have not
     * heard it yet. Whoever holds the outbox answers (the {@code SagaAnnouncer}'s adapter); the
     * store only refuses to judge such a case.
     */
    @FunctionalInterface
    interface Unasked {

        /** Every mark has left: the store judges every overdue case. */
        Unasked NOBODY = (sagaId, userId) -> false;

        /** @param userId the leaver, or null for a case opened before the id travelled */
        boolean stillWaiting(UUID sagaId, UUID userId);
    }

    /**
     * The retry counter's second half: the re-commanded purge has been handed to the outbox in the
     * transaction this call runs in, so the attempt counts against maxRetries now. The name is
     * older than that: until 2026-11-28 the transport called this once the broker had ACCEPTED the
     * re-command, which kept a dead broker from burning the retries. The outbox now makes a
     * committed command as good as sent, so the charge goes with the command, and a sweep that does
     * not commit has neither sent nor charged anything. A no-op unless the saga is still STARTED.
     * It also stamps {@code at} on the saga, which is what gives the participant its budget: the
     * overdue clock of {@link #sweepOverdue} restarts from this moment, so the next re-command —
     * or the capitulation — cannot happen before the whole purge timeout has passed since the
     * participant was last asked. The stamp is the CALLER's instant, from the same clock the
     * cutoff is derived from; a second clock (the database's) would put skew straight into that
     * budget. Returns whether the counter actually moved — false for the no-op on a finished or
     * unknown saga — so the caller re-commands, and meters, only what it charged.
     *
     * <p>{@code retriesSoFar} is the counter the sweep handed out with the candidate
     * ({@link Retry#retriesSoFar}), and the charge only applies while the row still reads that
     * way. An increment with no such condition is one charge PER SWEEPER: nothing stops two
     * sweeps (two pods mid-rollout, say) from selecting the same overdue saga and both charging
     * it, and the counter then runs 0 → 2 in a round the budget sized for one. Half the retries a
     * case is supposed to get, spent silently, and no later pass can tell the number is wrong.
     * The sweeper that loses the charge has nothing to say either: the winner's re-command is
     * already in the outbox.
     */
    boolean retryDelivered(UUID sagaId, int retriesSoFar, Instant at);

    /**
     * PII retention: drop finished sagas (and their confirmations) untouched since before
     * {@code olderThan}; returns how many sagas went. Finished means the account's fate is known: a
     * case still waiting for it holds somebody's hidden content. That is enough: the outcome left in the
     * outbox row the finishing transaction wrote, which carries its own copy of everything it
     * says, so the saga row owes the world nothing by then. (Until 2026-11-28 this also demanded
     * the announced mark, which a saga only earned once the transport had proven the publish.)
     * Deleting a saga also forgets its fact_id, so a replay of a very old fact would fork a fresh
     * saga for an account that no longer exists — accepted, because Kafka's upstream retention is
     * far shorter than this threshold and such a replay cannot reach us in practice.
     */
    int deleteFinishedBefore(Instant olderThan);
}
