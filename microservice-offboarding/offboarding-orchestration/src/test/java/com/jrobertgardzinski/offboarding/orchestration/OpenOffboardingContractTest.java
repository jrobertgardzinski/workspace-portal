package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.util.Optional;
import java.util.UUID;

/**
 * A case is opened and its first command is said together, or not at all: a case nobody was
 * commanded for would wait out its whole timeout for confirmations nobody was asked to send.
 */
class OpenOffboardingContractTest
        extends AllOrNothingContract<OpenOffboarding.Input, OpenOffboarding.Result> {

    private final SagaWorld world = new SagaWorld();

    @Override
    protected FakeTransactions transactions() {
        return world.database;
    }

    @Override
    protected AllOrNothing<OpenOffboarding.Input, OpenOffboarding.Result> orchestration() {
        return new OpenOffboarding(
                new BeginOffboarding(world.sagas, SagaWorld.PARTICIPANTS),
                world.announcer,
                SagaWorld.at(SagaWorld.T0));
    }

    @Override
    protected OpenOffboarding.Input input() {
        UUID factId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        return new OpenOffboarding.Input(
                () -> factId,
                () -> SagaWorld.LEAVER,
                Optional::empty,
                Optional::empty,
                () -> userId,
                () -> "SELF");
    }

    @Override
    protected Object state() {
        return world.state();
    }
}
