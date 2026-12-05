package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sweeper judges only a case whose participants have heard it. An outbox does not send in the
 * order it was written, so a case given up on while its mark still waited had its compensation
 * leave first and the mark after it: the content was restored, then hidden again, and identity
 * had been told the portal failed (races, {@code a-sweep-that-fails}).
 */
class SweepOverdueSagasTest {

    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(10);

    private final SagaWorld world = new SagaWorld();
    private final OrchestrationRunner runner = new OrchestrationRunner(world.database);

    private SweepOverdueSagas.Result.Swept sweepWithNoRetriesLeft() {
        SweepOverdueSagas sweep = new SweepOverdueSagas(
                new SweepOverdue(world.sagas, PURGE_TIMEOUT, 0, Duration.ofDays(30)),
                world.announcer,
                SagaWorld.at(SagaWorld.T0.plus(PURGE_TIMEOUT).plusSeconds(1)));
        return (SweepOverdueSagas.Result.Swept) runner.run(sweep, new SweepOverdueSagas.Input());
    }

    @Test
    @DisplayName("a case whose mark still waits in the outbox is not given up on")
    void a_waiting_mark_holds_the_case() {
        UUID saga = world.aCaseUnderWay(UUID.randomUUID(), SagaWorld.T0);
        world.marksStillWaiting.add(saga);

        SweepOverdueSagas.Result.Swept held = sweepWithNoRetriesLeft();

        assertEquals(List.of(), held.compensated(),
                "the case was given up on while its mark had not left: the compensation would "
                        + "overtake it");
        assertTrue(world.said.isEmpty(), "the held case still said something: " + world.said);
    }

    @Test
    @DisplayName("once the mark has left, the same case is given up on")
    void a_mark_that_left_lets_the_sweep_decide() {
        UUID saga = world.aCaseUnderWay(UUID.randomUUID(), SagaWorld.T0);
        world.marksStillWaiting.add(saga);
        sweepWithNoRetriesLeft();
        world.marksStillWaiting.remove(saga);

        SweepOverdueSagas.Result.Swept swept = sweepWithNoRetriesLeft();

        assertEquals(List.of(saga), swept.compensated().stream().map(c -> c.sagaId()).toList(),
                "holding the case was a pardon, not a pause: nobody will ever give up on it");
        assertEquals(List.of("RESTORE " + saga, "PURGE_FAILED " + saga), world.said);
    }
}
