package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.usecase.SweepOverdue;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.time.Duration;
import java.util.UUID;

/**
 * A retry is charged and its re-command is said together, or not at all: a retry charged in
 * silence spends the case's budget on commands nobody heard, and gives up on it sooner.
 *
 * <p>The world holds one case nobody answered for in time, so the sweep has a retry to pay for.
 */
class SweepOverdueSagasContractTest
        extends AllOrNothingContract<SweepOverdueSagas.Input, SweepOverdueSagas.Result> {

    private static final Duration PURGE_TIMEOUT = Duration.ofMinutes(10);

    private final SagaWorld world = new SagaWorld();

    {
        world.aCaseUnderWay(UUID.randomUUID(), SagaWorld.T0);
    }

    @Override
    protected FakeTransactions transactions() {
        return world.database;
    }

    @Override
    protected AllOrNothing<SweepOverdueSagas.Input, SweepOverdueSagas.Result> orchestration() {
        return new SweepOverdueSagas(
                new SweepOverdue(world.sagas, PURGE_TIMEOUT),
                world.announcer,
                SagaWorld.at(SagaWorld.T0.plus(PURGE_TIMEOUT).plusSeconds(1)));
    }

    @Override
    protected SweepOverdueSagas.Input input() {
        return new SweepOverdueSagas.Input();
    }

    @Override
    protected Object state() {
        return world.state();
    }
}
