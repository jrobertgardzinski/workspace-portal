package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.contract.AllOrNothingContract;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;

import java.util.Optional;
import java.util.UUID;

/**
 * The confirmation that completes a case, the command to erase and the verdict for identity go
 * together, or not at all: a case completed in silence leaves the leaver's content reserved for
 * ever and identity waiting for an answer that was never said.
 *
 * <p>The input is the LAST confirmation of the quorum, because only that one writes all three.
 */
class RecordPurgeConfirmationContractTest
        extends AllOrNothingContract<RecordPurgeConfirmation.Input, RecordPurgeConfirmation.Result> {

    private final SagaWorld world = new SagaWorld();
    private final UUID leaver = UUID.randomUUID();
    private final UUID saga = world.aCaseUnderWay(leaver, SagaWorld.T0);

    {
        world.sagas.confirm(leaver, saga, "memes", SagaWorld.PARTICIPANTS, SagaWorld.T0.plusSeconds(1));
    }

    @Override
    protected FakeTransactions transactions() {
        return world.database;
    }

    @Override
    protected AllOrNothing<RecordPurgeConfirmation.Input, RecordPurgeConfirmation.Result> orchestration() {
        return new RecordPurgeConfirmation(
                new RecordConfirmation(world.sagas, SagaWorld.PARTICIPANTS),
                world.announcer,
                SagaWorld.at(SagaWorld.T0.plusSeconds(2)));
    }

    @Override
    protected RecordPurgeConfirmation.Input input() {
        return new RecordPurgeConfirmation.Input(
                () -> leaver,
                () -> Optional.of(saga),
                () -> "comments");
    }

    @Override
    protected Object state() {
        return world.state();
    }
}
