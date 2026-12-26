package com.jrobertgardzinski.offboarding.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.offboarding.domain.FakeSagaStore;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.offboarding.orchestration.SettleContent;
import com.jrobertgardzinski.offboarding.orchestration.SweepOverdueSagas;
import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The outbox, end to end at the router level: what a case says is written in the SAME transaction
 * as the change it announces, so a change that commits has said its words and a change that rolls
 * back has said none — the guarantee the outcome needs to survive a crash between the state flip
 * and the send.
 *
 * <p>This test pinned the mini-outbox until 2026-11-28: finishing a saga did not announce it, the
 * Kafka loop earned the announced mark only after a proven publish, and the sweep re-published
 * whatever never got the mark. All of that was the transport's, and none of it is left: the
 * scenarios say their words inside their transaction now, through the {@code SagaAnnouncer} port.
 * So the store here and the outbox the port writes into are tables of ONE database
 * ({@link FakeTransactions}), and the runner opens its transactions there — a rollback takes the
 * saga row and the words back together, as Postgres does in production.
 */
@Epic("Saga")
@Feature("Outcome outbox")
class OutcomeOutboxTest {

    private static final String LEAVER = "leaver@example.com";

    private final FakeTransactions database = new FakeTransactions();
    private final FakeSagaStore store = new FakeSagaStore(database);
    /** What left the outbox, in the order it left: only ever what committed. */
    private final List<SagaMessage> sent = new ArrayList<>();
    private final InMemoryOutbox<SagaMessage> outbox = new InMemoryOutbox<>(database, sent::add);
    private Instant now = Instant.parse("2026-07-11T12:00:00Z");

    private EventsRouter routerWith(Set<String> participants) {
        Clock clock = new Clock() {
            @Override
            public Instant instant() {
                return now;
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }
        };
        RenderingAnnouncer announcer = new RenderingAnnouncer(outbox::append);
        return new EventsRouter(
                new OpenOffboarding(new BeginOffboarding(store, participants), announcer, clock),
                new RecordPurgeConfirmation(new RecordConfirmation(store, participants), announcer, clock),
                new SettleContent(new DecideByAccountFate(store), announcer, clock),
                new SweepOverdueSagas(new SweepOverdue(store, Duration.ofMinutes(2)), announcer, clock),
                new OrchestrationRunner(database), new ObjectMapper());
    }

    @Test
    void the_verdict_commits_with_the_completion() {
        EventsRouter router = routerWith(Set.of("memes"));
        router.handle(Source.SECURITY, fact());
        router.handle(Source.participant("memes"), confirmation());

        // the mark that opened the case, then the verdict that lets identity delete the account.
        // Nothing is erased yet: that waits for identity's answer
        assertEquals(List.of(SagaMessages.MARK_COMMAND, "PORTAL_CONTENT_PURGED"),
                types(), "the completing confirmation closes the saga and announces it");
        assertEquals("COMPLETED", store.all().getFirst().state);
    }

    @Test
    void a_completion_that_rolls_back_has_said_nothing() {
        EventsRouter router = routerWith(Set.of("memes"));
        router.handle(Source.SECURITY, fact());
        int afterTheMark = sent.size();

        // the crash in the bad window, moved where it can no longer hurt: the transaction that
        // completes the saga dies before its commit, and takes its words with it
        database.failBeforeCommit();
        assertThrows(FakeTransactions.InjectedFailure.class,
                () -> router.handle(Source.participant("memes"), confirmation()));
        assertEquals(afterTheMark, sent.size(), "a word left a transaction that never committed");
        assertEquals("STARTED", store.all().getFirst().state, "and the completion went with it");

        // the broker redelivers the confirmation it was never acknowledged for, and the case
        // completes — saying its word exactly once
        router.handle(Source.participant("memes"), confirmation());
        assertEquals(List.of(SagaMessages.MARK_COMMAND, "PORTAL_CONTENT_PURGED"),
                types());
    }

    @Test
    void the_erasure_commits_with_the_word_that_the_account_is_gone() {
        EventsRouter router = routerWith(Set.of("memes"));
        router.handle(Source.SECURITY, fact());
        router.handle(Source.participant("memes"), confirmation());
        String accountGone = "{\"type\":\"ACCOUNT_GONE\",\"caseId\":\"" + store.all().getFirst().id + "\",\"version\":1}";

        database.failBeforeCommit();
        assertThrows(FakeTransactions.InjectedFailure.class, () -> router.handle(Source.SECURITY, accountGone));
        assertEquals(List.of(SagaMessages.MARK_COMMAND, "PORTAL_CONTENT_PURGED"), types());

        router.handle(Source.SECURITY, accountGone);
        router.handle(Source.SECURITY, accountGone);   // a redelivery settles nothing twice
        assertEquals(List.of(SagaMessages.MARK_COMMAND, "PORTAL_CONTENT_PURGED", SagaMessages.ERASE_COMMAND), types());
    }

    @Test
    void a_finished_case_is_never_announced_again() {
        EventsRouter router = routerWith(Set.of("memes"));
        router.handle(Source.SECURITY, fact());
        router.handle(Source.participant("memes"), confirmation());
        int finished = sent.size();

        // the sweep used to re-publish any finished case the transport had not marked; there is
        // no such case any more, so however late it comes it has nothing to say about this one
        now = now.plus(Duration.ofHours(1));
        router.sweepOverdue();

        assertEquals(finished, sent.size(), "the sweep said something about a case that was settled");
    }

    @Test
    void the_instantly_clean_outcome_rides_the_same_outbox() {
        EventsRouter bare = routerWith(Set.of());

        database.failBeforeCommit();
        assertThrows(FakeTransactions.InjectedFailure.class, () -> bare.handle(Source.SECURITY, fact()));
        assertEquals(List.of(), types(), "even the no-participants shortcut says nothing it did not commit");

        bare.handle(Source.SECURITY, fact());
        assertEquals(List.of("PORTAL_CONTENT_PURGED"), types(),
                "and says its verdict with the opening that completed the case");
    }

    private List<String> types() {
        return sent.stream().map(SagaMessage::type).toList();
    }

    private static String fact() {
        return "{\"id\":\"" + UUID.nameUUIDFromBytes(("fact:" + LEAVER).getBytes()) + "\","
                + "\"type\":\"ACCOUNT_DELETION_REQUESTED\",\"email\":\"" + LEAVER + "\","
                + "\"userId\":\"" + RouterFixture.idOf(LEAVER) + "\",\"version\":1}";
    }

    private static String confirmation() {
        return "{\"type\":\"USER_CONTENT_PURGED\",\"userId\":\"" + RouterFixture.idOf(LEAVER)
                + "\",\"version\":1}";
    }
}
