package com.jrobertgardzinski.offboarding.domain;

import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The fake takes its writes back with the database it is given, as the saga table behind the port does. */
@Epic("Saga")
@Feature("Fakes roll back")
class FakeSagaStoreRollbackTest {

    private static final Instant T0 = Instant.parse("2026-11-28T12:00:00Z");
    private static final Set<String> QUORUM = Set.of("memes", "comments");

    @Test
    @DisplayName("a transaction that fails leaves the sagas as they were before it, the case it opened included")
    void a_failed_transaction_leaves_the_sagas_as_they_were() {
        FakeTransactions database = new FakeTransactions();
        FakeSagaStore store = new FakeSagaStore(database);
        UUID leaver = UUID.randomUUID();
        UUID first = store.start(opening(UUID.randomUUID(), "leaver@example.com", leaver), T0);
        store.confirm(leaver, first, "memes", QUORUM, T0);

        UUID laterFact = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> database.inTransaction(() -> {
            // the last confirmation completes the case, and the step after it fails
            assertTrue(store.confirm(leaver, first, "comments", QUORUM, T0.plusSeconds(1))
                    .orElseThrow().completedSaga());
            store.markAnnounced(first);
            store.start(opening(laterFact, "someone@example.com", UUID.randomUUID()), T0.plusSeconds(1));
            throw new IllegalStateException("the step after it failed");
        }));

        FakeSagaStore.Saga after = store.all().getFirst();
        assertEquals(1, store.all().size(), "a case opened in a transaction that rolled back was never opened");
        assertEquals("STARTED", after.state, "a completion that rolled back never happened");
        assertEquals(Set.of("memes"), after.confirmed, "and neither did the confirmation that made it");
        assertEquals(false, after.announced);
        assertEquals(T0, after.updatedAt);
        assertTrue(store.confirm(leaver, first, "comments", QUORUM, T0.plusSeconds(2)).orElseThrow().completedSaga(),
                "the redelivered confirmation completes the case it found still waiting");
    }

    private static Opening opening(UUID factId, String email, UUID userId) {
        return new Opening(factId, email, null, null, QUORUM, "SELF", userId);
    }
}
