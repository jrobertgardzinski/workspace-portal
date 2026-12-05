package com.jrobertgardzinski.offboarding.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;

import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/**
 * The {@link SagaAnnouncer} port as everything but production has it: each sentence spelt by the
 * real {@link SagaMessages} — the class the production adapter spells it with, so the bytes a test
 * reads are the bytes the pacts pin — and handed to {@code wire}, which is whatever the test calls
 * a transport: a list to read back, an outbox in a simulated database, a lane of a simulated broker.
 *
 * <p>In this module's test-jar because the estate's simulations in portal-specs need the same
 * thing, and a second copy of these five lines is a second place the saga could be spelt wrong.
 */
public final class RenderingAnnouncer implements SagaAnnouncer {

    private final SagaMessages messages;
    private final Consumer<SagaMessage> wire;
    private final BiPredicate<UUID, UUID> markStillWaiting;

    public RenderingAnnouncer(Consumer<SagaMessage> wire) {
        this(new SagaMessages(new ObjectMapper()), wire);
    }

    /** A wire that hands every word on at once, so no mark ever waits to leave. */
    public RenderingAnnouncer(SagaMessages messages, Consumer<SagaMessage> wire) {
        this(messages, wire, (sagaId, userId) -> false);
    }

    /**
     * A wire that can hold words back — an outbox a dead process left rows in — and so has to say
     * which case's mark is still waiting ({@link SagaAnnouncer#markStillWaiting}).
     */
    public RenderingAnnouncer(SagaMessages messages, Consumer<SagaMessage> wire,
                              BiPredicate<UUID, UUID> markStillWaiting) {
        this.messages = messages;
        this.wire = wire;
        this.markStillWaiting = markStillWaiting;
    }

    @Override
    public void commandMark(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        wire.accept(messages.mark(sagaId, userId, policy, initiatedBy));
    }

    @Override
    public void commandErase(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        wire.accept(messages.erase(sagaId, userId, policy, initiatedBy));
    }

    @Override
    public void commandRestore(UUID sagaId, UUID userId) {
        wire.accept(messages.restore(sagaId, userId));
    }

    @Override
    public void announcePurged(UUID sagaId, UUID userId, String email, UUID securitySagaId) {
        wire.accept(messages.purged(sagaId, userId, email, securitySagaId));
    }

    @Override
    public void announcePurgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                                    Set<String> confirmed) {
        wire.accept(messages.purgeFailed(sagaId, userId, email, securitySagaId, confirmed));
    }

    @Override
    public boolean markStillWaiting(UUID sagaId, UUID userId) {
        return markStillWaiting.test(sagaId, userId);
    }
}
