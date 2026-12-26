package com.jrobertgardzinski.offboarding.infrastructure;

import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.offboarding.domain.AccountFate;
import com.jrobertgardzinski.offboarding.domain.Compensated;
import com.jrobertgardzinski.offboarding.domain.Decided;
import com.jrobertgardzinski.offboarding.domain.Opening;
import com.jrobertgardzinski.offboarding.domain.Recorded;
import com.jrobertgardzinski.offboarding.domain.Retry;
import com.jrobertgardzinski.offboarding.domain.SweepResult;
import com.jrobertgardzinski.offboarding.domain.SagaStore;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Saga progress in the database — the same adapter runs against Postgres (prod) and H2 in PG mode
 * (dev/tests). Confirmations are ROWS keyed (saga, participant), never per-participant columns:
 * a new participant is a configuration entry, not a migration. Idempotence leans on the primary
 * key (a duplicate confirmation is unique-violation → ignored) and the STARTED→COMPLETED update
 * is the once-latch — exactly one caller sees the saga complete.
 *
 * <p>Three things are captured when a saga OPENS and never read back from configuration:
 * the leaver's policy (V3), security's handle on the deletion (V5 — the verdict echoes it, so a
 * late verdict cannot be matched to the wrong request by email address) and the quorum of
 * participants this case must reach (V6 — re-configuring the participants must not redefine
 * completeness for cases already under way).
 *
 * <p>Two more constraints do the same job for starting: {@code fact_id UNIQUE} (V1) catches a
 * replayed fact that races its twin past the read-before-insert, and {@code running_email UNIQUE}
 * (V2 — set while STARTED, NULLed by every finishing update) catches two facts racing to open a
 * second saga for one account. Losing either race is a 23505, and the loser adopts the winner's
 * saga.
 */
public class JdbcSagaStore implements SagaStore {

    private static final String UNIQUE_VIOLATION = "23505";

    private final DataSource dataSource;

    public JdbcSagaStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public UUID start(Opening opening, Instant at) {
        try (Connection connection = dataSource.getConnection()) {
            // two attempts at most: the read-then-insert can lose a race, but the UNIQUE
            // constraints turn the loss into a 23505 and the second read finds the winner's saga
            for (int attempt = 0; ; attempt++) {
                Optional<UUID> byFact = sagaOfFact(connection, opening.factId());
                if (byFact.isPresent()) {
                    return byFact.get();   // a replayed fact finds its saga, even a finished one
                }
                Optional<Target> running = runningSaga(connection, opening.email());
                if (running.isPresent()) {
                    // a second request joins the saga already underway — and hands it the handle
                    // of the security saga that is NOW waiting: security only asks again once its
                    // previous saga finished, so the older handle names a closed case and a
                    // verdict echoing it would land nowhere
                    adoptSecurityHandle(connection, running.get(), opening.securitySagaId());
                    adoptSelfRequest(connection, running.get(), opening.initiatedBy());
                    // and the join is REMEMBERED (V8). The running-saga lookup answers only while
                    // the case runs, so without this row a redelivery of this fact after the case
                    // finished would find nothing and open a second saga — re-commanding a purge
                    // on an account whose compensation had just given its content back
                    recordJoiningFact(connection, opening.factId(), running.get().id());
                    return running.get().id();
                }
                UUID id = UUID.randomUUID();
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO offboarding_sagas "
                                + "(id, fact_id, email, running_email, state, policy, "
                                + "security_saga_id, required_participants, initiated_by, "
                                + "created_at, updated_at, user_id) "
                                + "VALUES (?, ?, ?, ?, 'STARTED', ?, ?, ?, ?, ?, ?, ?)")) {
                    insert.setObject(1, id);
                    insert.setObject(2, opening.factId());
                    insert.setString(3, opening.email());
                    insert.setString(4, opening.email());   // one-running-saga-per-email latch (V2)
                    insert.setString(5, opening.policy());  // the leaver's choices, verbatim (V3)
                    insert.setObject(6, opening.securitySagaId());   // security's handle (V5)
                    insert.setString(7, joined(opening.participants()));   // the quorum (V6)
                    insert.setString(8, opening.initiatedBy());   // the legal basis (V7)
                    insert.setTimestamp(9, Timestamp.from(at));
                    insert.setTimestamp(10, Timestamp.from(at));
                    insert.setObject(11, opening.userId());   // the leaver's identity, when stated
                    insert.executeUpdate();
                    return id;
                } catch (SQLException raced) {
                    if (!UNIQUE_VIOLATION.equals(raced.getSQLState()) || attempt > 0) {
                        throw raced;
                    }
                    // fact_id or running_email collided: someone inserted between our read and
                    // our insert — loop once more and adopt their saga instead of failing
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not start offboarding saga", e);
        }
    }

    /**
     * The saga this fact already belongs to — whether it OPENED it (V1's unique fact_id) or merely
     * joined it (V8). Both, because both were answered with a saga id once, and a fact that gets
     * two different answers on two deliveries is the fork this lookup exists to prevent.
     */
    private static Optional<UUID> sagaOfFact(Connection connection, UUID factId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id FROM offboarding_sagas WHERE fact_id = ? "
                        + "UNION ALL "
                        + "SELECT saga_id FROM offboarding_saga_facts WHERE fact_id = ?")) {
            select.setObject(1, factId);
            select.setObject(2, factId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? Optional.of(rows.getObject(1, UUID.class)) : Optional.empty();
            }
        }
    }

    /** The joining fact's row; a redelivery racing its twin loses on the primary key, which is
     *  the same answer as writing it — the fact already points at this saga. */
    private static void recordJoiningFact(Connection connection, UUID factId, UUID sagaId)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO offboarding_saga_facts (fact_id, saga_id) VALUES (?, ?)")) {
            insert.setObject(1, factId);
            insert.setObject(2, sagaId);
            insert.executeUpdate();
        } catch (SQLException duplicate) {
            if (!UNIQUE_VIOLATION.equals(duplicate.getSQLState())) {
                throw duplicate;
            }
        }
    }

    @Override
    public Optional<Recorded> confirm(UUID userId, UUID sagaId, String participant,
                                      Set<String> required, Instant at) {
        try (Connection connection = dataSource.getConnection()) {
            // fresh confirmations echo the saga id the command carried — the precise address,
            // and the FINAL word: a sagaId whose saga is no longer STARTED is a stray from a
            // closed case, treated like a confirmation for an unknown saga. It must NOT fall
            // back to the lookup by leaver — that would let an echo of a finished case land on a
            // NEWER saga for the same account. That fallback exists solely for confirmations
            // without the sagaId field (old producers).
            Optional<Target> target;
            if (sagaId != null) {
                target = startedSaga(connection, sagaId);
            } else {
                target = runningSagaOfUser(connection, userId);
            }
            if (target.isEmpty()) {
                return Optional.empty();   // a stray — no saga is waiting for this
            }
            UUID saga = target.get().id();
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO offboarding_confirmations (saga_id, participant, confirmed_at) "
                            + "VALUES (?, ?, ?)")) {
                insert.setObject(1, saga);
                insert.setString(2, participant);
                insert.setTimestamp(3, Timestamp.from(at));
                insert.executeUpdate();
            } catch (SQLException duplicate) {
                if (!UNIQUE_VIOLATION.equals(duplicate.getSQLState())) {
                    throw duplicate;
                }
            }
            // the quorum this saga OPENED with, never the current configuration: a shortened
            // OFFBOARDING_PARTICIPANTS would otherwise close a case whose missing participant was
            // commanded and never answered, and a lengthened one would make the case wait for a
            // participant that never got a command
            Set<String> quorum = target.get().recordedParticipants().orElse(required);
            boolean completed = confirmedParticipants(connection, saga).containsAll(quorum)
                    && completeStarted(connection, saga, at);
            return Optional.of(new Recorded(saga, target.get().securitySagaId(), completed,
                    target.get().policy(), target.get().initiatedBy(), target.get().userId(),
                    target.get().email()));
        } catch (SQLException e) {
            throw new IllegalStateException("could not record purge confirmation", e);
        }
    }

    @Override
    public boolean complete(UUID sagaId, Instant at) {
        // the saga NAMED, and only while it waits for nobody: the quorum on the row (V6) outranks
        // the caller's current configuration here exactly as it does in confirm() above. NULL —
        // a row from before the column — still defers to the caller, which is why the guard
        // spells out both spellings of "no quorum recorded"
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE offboarding_sagas SET state = 'COMPLETED', "
                             + "updated_at = ? WHERE id = ? AND state = 'STARTED' "
                             + "AND (required_participants IS NULL OR required_participants = '')")) {
            update.setTimestamp(1, Timestamp.from(at));
            update.setObject(2, sagaId);
            return update.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("could not complete offboarding saga", e);
        }
    }

    @Override
    public Optional<Decided> decide(UUID sagaId, AccountFate fate, Instant at) {
        // the first word wins on the row itself; giving the address back goes in the same statement
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE offboarding_sagas SET account_fate = ?, running_email = NULL, updated_at = ? "
                             + "WHERE id = ? AND state = 'COMPLETED' AND account_fate IS NULL")) {
            update.setString(1, fate.name());
            update.setTimestamp(2, Timestamp.from(at));
            update.setObject(3, sagaId);
            return update.executeUpdate() == 1 ? decidedSaga(connection, sagaId) : Optional.empty();
        } catch (SQLException e) {
            throw new IllegalStateException("could not write down the account's fate", e);
        }
    }

    @Override
    public Optional<Decided> decided(UUID sagaId) {
        try (Connection connection = dataSource.getConnection()) {
            return decidedSaga(connection, sagaId);
        } catch (SQLException e) {
            throw new IllegalStateException("could not read the account's fate", e);
        }
    }

    private static Optional<Decided> decidedSaga(Connection connection, UUID sagaId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT account_fate, user_id, policy, initiated_by FROM offboarding_sagas decided "
                        + "WHERE id = ? AND account_fate IS NOT NULL AND NOT EXISTS "
                        + "(SELECT 1 FROM offboarding_sagas newer "
                        + "WHERE newer.user_id = decided.user_id AND newer.account_fate IS NULL)")) {
            select.setObject(1, sagaId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next()
                        ? Optional.of(new Decided(sagaId, AccountFate.valueOf(rows.getString(1)),
                                rows.getObject(2, UUID.class), rows.getString(3), rows.getString(4)))
                        : Optional.empty();
            }
        }
    }

    @Override
    public SweepResult sweepOverdue(Instant cutoff, int maxRetries, Instant at, Unasked unasked) {
        List<Retry> retries = new ArrayList<>();
        List<Compensated> compensated = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            record Overdue(UUID id, String email, int retriesSoFar, String policy,
                           UUID securitySagaId, String initiatedBy, UUID userId) {
            }
            List<Overdue> overdue = new ArrayList<>();
            // updated_at, NOT created_at (V4 carries the index): the deadline is measured from the
            // last time the participant was ASKED, which is what retryDelivered() stamps. Measured
            // from birth, a saga past the deadline was a candidate again on every single pass, so
            // the whole retry budget burned down in three sweep intervals and the failure verdict
            // overtook the re-command the participant was still working on
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id, email, retries, policy, security_saga_id, initiated_by, user_id "
                            + "FROM offboarding_sagas "
                            + "WHERE state = 'STARTED' AND updated_at < ?")) {
                select.setTimestamp(1, Timestamp.from(cutoff));
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        overdue.add(new Overdue(rows.getObject(1, UUID.class),
                                rows.getString(2), rows.getInt(3), rows.getString(4),
                                rows.getObject(5, UUID.class), rows.getString(6),
                                rows.getObject(7, UUID.class)));
                    }
                }
            }
            for (Overdue saga : overdue) {
                if (unasked.stillWaiting(saga.id(), saga.userId())) {
                    // its mark is committed and has not left the outbox: the participant has not
                    // heard it, so its silence proves nothing yet. Neither charged nor given up
                    // on — the next pass asks again (see SagaStore#sweepOverdue)
                    continue;
                }
                if (saga.retriesSoFar() < maxRetries) {
                    // participants are idempotent, so re-commanding costs nothing — hand the
                    // candidate back WITHOUT counting: the attempt is charged by retryDelivered(),
                    // in the transaction that commits the resent PURGE_USER_CONTENT with it.
                    // Counting here would charge a sweep whose re-command never committed.
                    // The stored policy rides along so the re-command repeats the original
                    retries.add(new Retry(saga.id(), saga.email(), saga.policy(),
                            saga.initiatedBy(), saga.retriesSoFar(), saga.userId()));
                } else {
                    // retries exhausted — give up, freeing the email for a future saga, and tell
                    // the caller who DID confirm so the failure can name the partial purge
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE offboarding_sagas SET state = 'COMPENSATED', account_fate = 'STAYS', "
                                    + "running_email = NULL, updated_at = ? WHERE id = ? AND state = 'STARTED'")) {
                        update.setTimestamp(1, Timestamp.from(at));
                        update.setObject(2, saga.id());
                        if (update.executeUpdate() == 1) {
                            compensated.add(new Compensated(saga.id(), saga.email(),
                                    confirmedParticipants(connection, saga.id()),
                                    saga.securitySagaId(), saga.userId()));
                        }
                    }
                }
            }
            return new SweepResult(retries, compensated);
        } catch (SQLException e) {
            throw new IllegalStateException("could not compensate overdue sagas", e);
        }
    }

    @Override
    public boolean retryDelivered(UUID sagaId, int retriesSoFar, Instant at) {
        // the charge goes with the re-command (see SagaStore): only a sweep that commits the
        // re-command moves the counter, and the state guard keeps it off a finished saga.
        // updated_at moves with it, and it MATTERS: the sweep's overdue clock runs from this
        // stamp, so it is the participant's budget for the command just sent. That is why the
        // stamp is the caller's instant and no longer the database's CURRENT_TIMESTAMP — the
        // cutoff comes from the application clock, and comparing it against a second clock would
        // charge the leaver's content for the skew between them. Only STARTED sagas qualify, so
        // the finished states' age guards never see it. The updated-row count IS the answer:
        // 0 rows means the no-op on a finished or unknown saga, and the caller must neither
        // re-command nor meter what was never charged.
        // The retries guard is the second half of that honesty: the charge pays for the round the
        // sweep OFFERED, so it applies only while the counter still reads what that sweep read.
        // The SELECT that finds overdue sagas takes no lock (it does not need one — re-commanding
        // an idempotent participant twice costs nothing), so two sweepers can hold the same
        // candidate; without this condition both increments land and the case loses half its
        // budget in one round
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE offboarding_sagas SET retries = retries + 1, updated_at = ? "
                             + "WHERE id = ? AND state = 'STARTED' AND retries = ?")) {
            update.setTimestamp(1, Timestamp.from(at));
            update.setObject(2, sagaId);
            update.setInt(3, retriesSoFar);
            return update.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("could not count the delivered retry", e);
        }
    }

    @Override
    public int deleteFinishedBefore(Instant olderThan) {
        // children first, and inside the sweep's one transaction: if a later statement fails, all
        // three are taken back and the next sweep does the job again. Finished is enough — the
        // outcome left in an outbox row with the change that finished the saga, so nothing waits
        // on this row (outcome_announced, which this used to demand, is no longer written at all)
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement confirmations = connection.prepareStatement(
                    "DELETE FROM offboarding_confirmations WHERE saga_id IN "
                            + "(SELECT id FROM offboarding_sagas WHERE account_fate IS NOT NULL "
                            + "AND updated_at < ?)")) {
                confirmations.setTimestamp(1, Timestamp.from(olderThan));
                confirmations.executeUpdate();
            }
            // the joining facts go with their saga (V8), same window: the fact ids of a saga this
            // service has forgotten point at nothing worth finding
            try (PreparedStatement joiningFacts = connection.prepareStatement(
                    "DELETE FROM offboarding_saga_facts WHERE saga_id IN "
                            + "(SELECT id FROM offboarding_sagas WHERE account_fate IS NOT NULL "
                            + "AND updated_at < ?)")) {
                joiningFacts.setTimestamp(1, Timestamp.from(olderThan));
                joiningFacts.executeUpdate();
            }
            try (PreparedStatement sagas = connection.prepareStatement(
                    "DELETE FROM offboarding_sagas WHERE account_fate IS NOT NULL "
                            + "AND updated_at < ?")) {
                sagas.setTimestamp(1, Timestamp.from(olderThan));
                return sagas.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not apply the retention window", e);
        }
    }

    /**
     * A saga a confirmation can land on, with the two things the landing needs: the quorum the
     * saga OPENED with (empty when the row predates the column — then the caller's configuration
     * decides), security's handle on the deletion, which the verdict echoes, and the leaver's
     * stored policy, which the CLOSURE command carries back to the participants when the last
     * confirmation lands (they apply their rule at erasure time, not at mark time) — and the basis
     * the closure was requested under (V7), which decides whether that rule may be honoured.
     */
    private record Target(UUID id, Optional<Set<String>> recordedParticipants,
                          UUID securitySagaId, String policy, String initiatedBy, UUID userId,
                          String email) {
    }

    /** The running saga of one leaver, by id — a confirmation without a saga id lands here. */
    private static Optional<Target> runningSagaOfUser(Connection connection, UUID userId) throws SQLException {
        if (userId == null) {
            return Optional.empty();
        }
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, required_participants, security_saga_id, policy, initiated_by, user_id, email "
                        + "FROM offboarding_sagas "
                        + "WHERE user_id = ? AND state = 'STARTED'")) {
            select.setObject(1, userId);
            return target(select);
        }
    }

    private static Optional<Target> runningSaga(Connection connection, String email) throws SQLException {
        // running_email is the V2 latch column: set until the account's fate is known — so this is both
        // the lookup and the uniqueness the constraint enforces
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, required_participants, security_saga_id, policy, initiated_by, user_id, email "
                        + "FROM offboarding_sagas "
                        + "WHERE running_email = ?")) {
            select.setString(1, email);
            return target(select);
        }
    }

    private static Optional<Target> startedSaga(Connection connection, UUID sagaId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id, required_participants, security_saga_id, policy, initiated_by, user_id, email "
                        + "FROM offboarding_sagas "
                        + "WHERE id = ? AND state = 'STARTED'")) {
            select.setObject(1, sagaId);
            return target(select);
        }
    }

    private static Optional<Target> target(PreparedStatement select) throws SQLException {
        try (ResultSet rows = select.executeQuery()) {
            return rows.next()
                    ? Optional.of(new Target(rows.getObject(1, UUID.class),
                    parsed(rows.getString(2)), rows.getObject(3, UUID.class), rows.getString(4),
                    rows.getString(5), rows.getObject(6, UUID.class), rows.getString(7)))
                    : Optional.empty();
        }
    }

    /**
     * Security's handle on a saga a NEWER fact just joined. Left alone when the newer fact carried
     * none, so a producer without the field can never erase a handle a previous one supplied.
     */
    private static void adoptSecurityHandle(Connection connection, Target running, UUID securitySagaId)
            throws SQLException {
        if (securitySagaId == null || securitySagaId.equals(running.securitySagaId())) {
            return;
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE offboarding_sagas SET security_saga_id = ? WHERE id = ? AND account_fate IS NULL")) {
            update.setObject(1, securitySagaId);
            update.setObject(2, running.id());
            update.executeUpdate();
        }
    }

    /**
     * The one thing a JOINING fact may change besides the handle: an administrator's closure that
     * the account's OWNER then asks for themselves becomes the owner's, and the stored conditions
     * go with it.
     *
     * <p>Everything else about a joining fact is ignored on purpose — the opening fact's policy and
     * quorum are the case's, and a second request must not rewrite them. This is the exception
     * because the two are not the same KIND of request. A ban may keep what the community voted up;
     * a request from the person themselves may not, and folding that request into a running ban
     * would answer it with "we kept your popular memes" — which is not an erasure. It only ever
     * moves one way (ADMIN → SELF, never back), so an administrator cannot re-open conditions on a
     * case somebody asked for themselves.
     *
     * <p>Safe this late because the closure is built from this row, not from the fact: the marks
     * already sent are unconditional, and the rule is only read when the last confirmation lands.
     */
    private static void adoptSelfRequest(Connection connection, Target running, String initiatedBy)
            throws SQLException {
        // read through ClosureInitiator rather than compared as strings: an unrecognised word on
        // either side reads as SELF, which is the side that deletes — a basis nobody can spell must
        // not be the reason conditions survive somebody's own erasure request
        if (ClosureInitiator.of(initiatedBy) != ClosureInitiator.SELF
                || ClosureInitiator.of(running.initiatedBy()) != ClosureInitiator.ADMIN) {
            return;
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE offboarding_sagas SET initiated_by = ?, policy = NULL "
                        + "WHERE id = ? AND account_fate IS NULL")) {
            update.setString(1, ClosureInitiator.SELF.wire());
            update.setObject(2, running.id());
            update.executeUpdate();
        }
    }

    /**
     * The recorded quorum, comma-separated (participant names cannot contain a comma — the
     * configuration spec itself is comma-separated, see Main.parseParticipants). NULL means the
     * saga recorded nothing, which is NOT the same as an empty quorum: the former defers to the
     * caller's configuration, the latter is a saga that waits for nobody.
     */
    private static Optional<Set<String>> parsed(String stored) {
        if (stored == null) {
            return Optional.empty();
        }
        return Optional.of(stored.isEmpty() ? Set.of() : Set.of(stored.split(",")));
    }

    private static String joined(Set<String> participants) {
        return participants == null ? null : String.join(",", new TreeSet<>(participants));
    }

    private static Set<String> confirmedParticipants(Connection connection, UUID sagaId) throws SQLException {
        Set<String> confirmed = new HashSet<>();
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT participant FROM offboarding_confirmations WHERE saga_id = ?")) {
            select.setObject(1, sagaId);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    confirmed.add(rows.getString(1));
                }
            }
        }
        return confirmed;
    }

    /**
     * The once-latch: only the update that actually flips STARTED reports completion. The per-email
     * latch stays held until the account's fate is known (see {@link #decide}). What the
     * completion announces is not this store's business: the scenario says it, in the outbox, in
     * this same transaction.
     */
    private static boolean completeStarted(Connection connection, UUID sagaId, Instant at) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE offboarding_sagas SET state = 'COMPLETED', updated_at = ? "
                        + "WHERE id = ? AND state = 'STARTED'")) {
            update.setTimestamp(1, Timestamp.from(at));
            update.setObject(2, sagaId);
            return update.executeUpdate() == 1;
        }
    }
}
