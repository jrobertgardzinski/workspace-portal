package com.jrobertgardzinski.offboarding.domain;

import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.offboarding.domain.SagaStore;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryTable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A test double, and it lives with the tests on purpose. It used to sit in main beside the JDBC
 * adapter, where nothing in production ever constructed it — the identity service already keeps
 * its in-memory doubles in the module that drives the specs, and this is the same rule.
 *
 * <p>Published in this module's test-jar so the boundary tests, which drive the real loop against
 * a real broker, can still use one store instead of growing a second copy.
 *
 * <p>The same transition semantics as the JDBC store, in two tables that roll back with the
 * database they are given ({@link InMemoryTable}): a scenario that fails half-way leaves no saga
 * opened, confirmed or charged, exactly as a transaction that does not commit takes its UPDATE
 * along. That is why a {@link Saga} is never changed where it lies: every transition below builds
 * the next row and puts it in place of the old one, so the table's copy of its rows at the start of
 * a transaction is a real snapshot and not a list of references to rows that kept moving.
 */
public class FakeSagaStore implements SagaStore {

    /**
     * One saga's progress, as it stood when it was read — package-visible fields for the tests'
     * state fingerprints. Immutable: the store replaces a row whole on every transition, so a row
     * somebody read earlier keeps saying what was true then.
     */
    public static final class Saga {
        public final UUID id;
        public final UUID factId;
        public final String email;
        public final String state;
        public final Instant createdAt;
        public final Instant updatedAt;
        public final Set<String> confirmed;
        /** The mini-outbox flag: set only after the outcome demonstrably reached the broker. */
        public final boolean announced;
        public final int retries;
        /** The leaver's choices as stored at start — verbatim JSON, or null (see V3). A joining
         *  fact may still drop them: an ADMIN's case that the account's own owner then asks for
         *  loses its conditions. */
        public final String policy;
        /** Security's handle on the deletion, echoed by the verdict — null when none (see V5). */
        public final UUID securitySagaId;
        /** The quorum this saga opened with, or null when none was recorded (see V6). */
        public final Set<String> requiredParticipants;
        /** Who asked for the closure — decides whether the policy may be honoured (see V7). */
        public final String initiatedBy;
        /** The leaver's identity as security stated it; null on a saga opened by an older fact. */
        public final UUID userId;

        private Saga(UUID id, UUID factId, String email, String state, Instant createdAt,
                     Instant updatedAt, Set<String> confirmed, boolean announced, int retries,
                     String policy, UUID securitySagaId, Set<String> requiredParticipants,
                     String initiatedBy, UUID userId) {
            this.id = id;
            this.factId = factId;
            this.email = email;
            this.state = state;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
            this.confirmed = Set.copyOf(confirmed);
            this.announced = announced;
            this.retries = retries;
            this.policy = policy;
            this.securitySagaId = securitySagaId;
            this.requiredParticipants = requiredParticipants == null
                    ? null : Set.copyOf(requiredParticipants);
            this.initiatedBy = initiatedBy;
            this.userId = userId;
        }

        /** A case just opened: STARTED, nobody confirmed, nothing announced, no retry charged. */
        static Saga opened(UUID id, UUID factId, String email, String policy, UUID securitySagaId,
                           Set<String> requiredParticipants, Instant createdAt, String initiatedBy,
                           UUID userId) {
            return new Saga(id, factId, email, "STARTED", createdAt, createdAt, Set.of(), false, 0,
                    policy, securitySagaId, requiredParticipants, initiatedBy, userId);
        }

        private Saga handedTo(UUID newSecuritySagaId) {
            return new Saga(id, factId, email, state, createdAt, updatedAt, confirmed, announced,
                    retries, policy, newSecuritySagaId, requiredParticipants, initiatedBy, userId);
        }

        /** The owner's own request: the case is theirs now, and an administrator's conditions go. */
        private Saga adoptedByItsOwner() {
            return new Saga(id, factId, email, state, createdAt, updatedAt, confirmed, announced,
                    retries, null, securitySagaId, requiredParticipants, ClosureInitiator.SELF.wire(),
                    userId);
        }

        private Saga confirmedBy(String participant) {
            Set<String> more = new HashSet<>(confirmed);
            more.add(participant);
            return new Saga(id, factId, email, state, createdAt, updatedAt, more, announced,
                    retries, policy, securitySagaId, requiredParticipants, initiatedBy, userId);
        }

        private Saga finishedAs(String finalState, Instant at) {
            return new Saga(id, factId, email, finalState, createdAt, at, confirmed, announced,
                    retries, policy, securitySagaId, requiredParticipants, initiatedBy, userId);
        }

        private Saga retriedAt(Instant at) {
            return new Saga(id, factId, email, state, createdAt, at, confirmed, announced,
                    retries + 1, policy, securitySagaId, requiredParticipants, initiatedBy, userId);
        }

        private Saga markedAnnounced() {
            return new Saga(id, factId, email, state, createdAt, updatedAt, confirmed, true,
                    retries, policy, securitySagaId, requiredParticipants, initiatedBy, userId);
        }

        private boolean finished() {
            return "COMPLETED".equals(state) || "COMPENSATED".equals(state);
        }
    }

    private final InMemoryTable<UUID, Saga> sagas;
    /** Every fact ever answered with a saga id, the one that OPENED it and the ones that merely
     *  joined it — mirrors V8, without which a joining fact's redelivery forks a second saga
     *  once the case it joined has finished. */
    private final InMemoryTable<UUID, UUID> sagaByFact;

    /** The sagas as rows of {@code database}: a transaction there that rolls back takes its changes here back too. */
    public FakeSagaStore(FakeTransactions database) {
        this.sagas = new InMemoryTable<>(database);
        this.sagaByFact = new InMemoryTable<>(database);
    }

    /** A database of its own, which nothing else in the test opens a transaction in. */
    public FakeSagaStore() {
        this(new FakeTransactions());
    }

    @Override
    public UUID start(Opening opening, Instant at) {
        Optional<UUID> replayed = sagaByFact.find(opening.factId());
        if (replayed.isPresent()) {
            return replayed.get();
        }
        Optional<Saga> running = running(opening.email());
        if (running.isPresent()) {
            Saga joined = running.get();
            // a joining fact hands the running saga the handle of the security saga now waiting —
            // mirrors the JDBC adapter, including leaving it alone when the fact carried none
            if (opening.securitySagaId() != null) {
                joined = joined.handedTo(opening.securitySagaId());
            }
            // and the one other thing a joining fact may change: an administrator's closure that
            // the OWNER then asks for themselves becomes the owner's, conditions dropped. Only
            // ever ADMIN → SELF; mirrors the JDBC adapter (see JdbcSagaStore#adoptSelfRequest)
            if (ClosureInitiator.of(opening.initiatedBy()) == ClosureInitiator.SELF
                    && ClosureInitiator.of(joined.initiatedBy) == ClosureInitiator.ADMIN) {
                joined = joined.adoptedByItsOwner();
            }
            sagas.put(joined.id, joined);
            sagaByFact.put(opening.factId(), joined.id);   // the join, remembered (V8)
            return joined.id;
        }
        Saga saga = Saga.opened(UUID.randomUUID(), opening.factId(), opening.email(), opening.policy(),
                opening.securitySagaId(), opening.participants(), at, opening.initiatedBy(),
                opening.userId());
        sagas.put(saga.id, saga);
        sagaByFact.put(saga.factId, saga.id);
        return saga.id;
    }

    @Override
    public Optional<Recorded> confirm(UUID userId, UUID sagaId, String participant,
                                      Set<String> required, Instant at) {
        // the saga id, when echoed, is the precise address AND the final word: a stale id (the
        // saga no longer STARTED) is a stray from a closed case, never an email fallback — the
        // fallback exists solely for confirmations without the field. Mirrors the JDBC adapter.
        Optional<Saga> target = sagaId != null
                ? sagas.find(sagaId).filter(saga -> "STARTED".equals(saga.state))
                : runningOf(userId);
        return target.map(found -> {
            Saga saga = found.confirmedBy(participant);
            // the quorum the saga opened with wins over the caller's configuration whenever it
            // recorded one — mirrors the JDBC adapter
            Set<String> quorum = saga.requiredParticipants == null
                    ? required : saga.requiredParticipants;
            if (saga.confirmed.containsAll(quorum)) {
                saga = saga.finishedAs("COMPLETED", at);   // the once-latch: running() no longer finds it
                sagas.put(saga.id, saga);
                // the policy rides back out with the completing confirmation: the caller sends
                // the CLOSURE command next, and that is what carries it to the participants
                return new Recorded(saga.id, saga.securitySagaId, true, saga.policy, saga.initiatedBy,
                        saga.userId, saga.email);
            }
            sagas.put(saga.id, saga);
            return new Recorded(saga.id, saga.securitySagaId, false, saga.policy, saga.initiatedBy,
                    saga.userId, saga.email);
        });
    }

    @Override
    public boolean complete(UUID sagaId, Instant at) {
        // the saga named, and only while it waits for nobody — mirrors the JDBC adapter, including
        // the null quorum (a saga that recorded none) deferring to the caller
        Optional<Saga> saga = sagas.find(sagaId);
        if (saga.isEmpty() || !"STARTED".equals(saga.get().state)
                || (saga.get().requiredParticipants != null && !saga.get().requiredParticipants.isEmpty())) {
            return false;
        }
        sagas.put(sagaId, saga.get().finishedAs("COMPLETED", at));
        return true;
    }

    @Override
    public SweepResult sweepOverdue(Instant cutoff, int maxRetries, Instant at) {
        List<Retry> retries = new ArrayList<>();
        List<Compensated> compensated = new ArrayList<>();
        for (Saga saga : sagas.all()) {
            // updatedAt, not createdAt: the deadline runs from the last delivered re-command —
            // mirrors the JDBC adapter (see SagaStore#sweepOverdue for why birth was wrong)
            if ("STARTED".equals(saga.state) && saga.updatedAt.isBefore(cutoff)) {
                if (saga.retries < maxRetries) {
                    // a candidate, not a charge: retryDelivered() moves the counter once the
                    // re-command reached the broker — mirrors the JDBC adapter. The stored
                    // policy rides along so the re-command repeats the original
                    retries.add(new Retry(saga.id, saga.email, saga.policy, saga.initiatedBy,
                            saga.retries, saga.userId));
                } else {
                    sagas.put(saga.id, saga.finishedAs("COMPENSATED", at));
                    compensated.add(new Compensated(saga.id, saga.email, Set.copyOf(saga.confirmed),
                            saga.securitySagaId, saga.userId));
                }
            }
        }
        return new SweepResult(retries, compensated);
    }

    @Override
    public boolean retryDelivered(UUID sagaId, int retriesSoFar, Instant at) {
        Optional<Saga> saga = sagas.find(sagaId);
        // the round the sweep offered, not just any round — mirrors the JDBC adapter's
        // "AND retries = ?", without which two sweepers charge one re-command twice
        if (saga.isPresent() && "STARTED".equals(saga.get().state) && saga.get().retries == retriesSoFar) {
            // the stamp that gives the participant its budget: the sweep's overdue clock restarts
            // here — mirrors the JDBC adapter, the caller's instant in both
            sagas.put(sagaId, saga.get().retriedAt(at));
            return true;   // charged — mirrors the JDBC adapter's updated-row count
        }
        return false;      // the no-op on a finished or unknown saga: nothing to meter
    }

    @Override
    public void markAnnounced(UUID sagaId) {
        sagas.find(sagaId).ifPresent(saga -> sagas.put(sagaId, saga.markedAnnounced()));
    }

    @Override
    public List<PendingOutcome> unannouncedOutcomes(Instant olderThan) {
        return sagas.all().stream()
                .filter(saga -> saga.finished() && !saga.announced && saga.updatedAt.isBefore(olderThan))
                .map(saga -> new PendingOutcome(saga.id, saga.email, saga.state,
                        "COMPENSATED".equals(saga.state) ? Set.copyOf(saga.confirmed) : Set.<String>of(),
                        saga.securitySagaId, saga.policy, saga.initiatedBy, saga.userId))
                .toList();
    }

    @Override
    public int deleteFinishedBefore(Instant olderThan) {
        List<UUID> gone = sagas.all().stream()
                .filter(saga -> saga.finished() && saga.announced && saga.updatedAt.isBefore(olderThan))
                .map(saga -> saga.id)
                .toList();
        gone.forEach(this::forgetRowAndClaims);
        return gone.size();
    }

    /**
     * Test seeding only: open a running saga under a KNOWN id — what a contract test needs so a
     * recorded confirmation example can echo the id of THE saga (a stale or unknown echoed id is
     * a stray by design; see the JDBC adapter's confirm()).
     */
    public UUID startWithId(UUID sagaId, UUID factId, String email, UUID userId, Instant at) {
        return startWithId(sagaId, factId, email, userId, null, at);
    }

    /** The same seeding, with security's handle on the deletion — for the verdict-echo tests. */
    public UUID startWithId(UUID sagaId, UUID factId, String email, UUID userId, UUID securitySagaId, Instant at) {
        Saga saga = Saga.opened(sagaId, factId, email, null, securitySagaId, null, at, null, userId);
        sagas.put(saga.id, saga);
        sagaByFact.put(saga.factId, saga.id);
        return saga.id;
    }

    /**
     * Test seeding only, and one of the two things a hand-made ROLLBACK needs: the row is gone, and
     * so is the fact's claim on it, so a redelivery of that fact opens the case again.
     *
     * <p>The JDBC twin has no such method and needs none — a transaction that does not commit takes
     * the INSERT with it, and so does this class when it is given the database the transaction is
     * open in. A consumer that stages its failed units of work by hand instead (portal-specs' races
     * layer, whose transactions are snapshots of its whole world) has no other way to put the table
     * back the way it found it.
     */
    public void forget(UUID sagaId) {
        forgetRowAndClaims(sagaId);
    }

    /**
     * Test seeding only, the other half of that hand-made rollback: a row read earlier goes back in
     * place of whatever stands under its id now. A row read from {@link #all()} is the saga as it
     * was at that moment, since none is ever changed in place.
     */
    public void putBack(Saga row) {
        sagas.put(row.id, row);
        sagaByFact.put(row.factId, row.id);
    }

    /** The observable state, for the generic idempotence test's fingerprints. */
    public List<Saga> all() {
        return sagas.all();
    }

    private void forgetRowAndClaims(UUID sagaId) {
        sagas.remove(sagaId);
        sagaByFact.snapshot().entrySet().stream()
                .filter(claim -> sagaId.equals(claim.getValue()))
                .map(Map.Entry::getKey)
                .toList()
                .forEach(sagaByFact::remove);
    }

    private Optional<Saga> running(String email) {
        return sagas.all().stream()
                .filter(saga -> saga.email.equals(email) && "STARTED".equals(saga.state))
                .findFirst();
    }

    private Optional<Saga> runningOf(UUID userId) {
        return sagas.all().stream()
                .filter(saga -> userId != null && userId.equals(saga.userId) && "STARTED".equals(saga.state))
                .findFirst();
    }
}
