package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.domain.Opening;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * What a scenario of this layer can change, for the tests of its transaction: the saga table and
 * the outbox everything the saga says leaves through. Both belong to ONE {@link FakeTransactions},
 * as in production they are tables of one database, so a rollback takes a case and its words back
 * together.
 */
final class SagaWorld {

    static final Instant T0 = Instant.parse("2026-11-28T12:00:00Z");
    static final Set<String> PARTICIPANTS = Set.of("memes", "comments");
    static final String LEAVER = "leaver@example.com";

    final FakeTransactions database = new FakeTransactions();
    final FakeSagaStore sagas = new FakeSagaStore(database);
    /** What left the outbox, in the order it left: only ever what committed. */
    final List<String> said = new ArrayList<>();
    private final InMemoryOutbox<String> outbox = new InMemoryOutbox<>(database, said::add);

    /** The port's sentences as rows of the outbox, each named by what it says. */
    final SagaAnnouncer announcer = new SagaAnnouncer() {
        @Override
        public void commandMark(UUID sagaId, UUID userId, String policy, String initiatedBy) {
            outbox.append("MARK " + sagaId);
        }

        @Override
        public void commandErase(UUID sagaId, UUID userId, String policy, String initiatedBy) {
            outbox.append("ERASE " + sagaId);
        }

        @Override
        public void commandRestore(UUID sagaId, UUID userId) {
            outbox.append("RESTORE " + sagaId);
        }

        @Override
        public void announcePurged(UUID sagaId, UUID userId, String email, UUID securitySagaId) {
            outbox.append("PURGED " + sagaId);
        }

        @Override
        public void announcePurgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                                        Set<String> confirmed) {
            outbox.append("PURGE_FAILED " + sagaId);
        }

        /** This outbox sends at the commit, so a mark waits only where a test says it does. */
        @Override
        public boolean markStillWaiting(UUID sagaId, UUID userId) {
            return marksStillWaiting.contains(sagaId);
        }
    };

    /** The cases whose mark a test has left in the outbox, unsent: a dead process's leftovers. */
    final Set<UUID> marksStillWaiting = new java.util.HashSet<>();

    static Clock at(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    /** A case under way for the leaver, opened before the scenario under test runs. */
    UUID aCaseUnderWay(UUID userId, Instant openedAt) {
        return sagas.start(
                new Opening(UUID.randomUUID(), LEAVER, null, null, PARTICIPANTS, "SELF", userId),
                openedAt);
    }

    /** A copy of everything a scenario can change: every case as it stands, and every word sent. */
    Object state() {
        List<String> cases = sagas.all().stream()
                .map(saga -> saga.id + " " + saga.state
                        + " confirmed=" + new TreeSet<>(saga.confirmed)
                        + " retries=" + saga.retries)
                .toList();
        return List.of(cases, List.copyOf(said));
    }
}
