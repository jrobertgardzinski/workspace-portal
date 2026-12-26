package com.jrobertgardzinski.offboarding.usecase;

import com.jrobertgardzinski.offboarding.domain.SagaStore;
import com.jrobertgardzinski.offboarding.domain.Decided;
import com.jrobertgardzinski.offboarding.domain.Recorded;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * One content participant confirmed its purge — addressed by the saga id it echoes from the
 * command, or by email for confirmations predating the field. Answers where the confirmation
 * landed: nothing at all for a stray, otherwise the saga and whether THIS confirmation was the
 * last required one (the caller then commands the erasure and announces the portal purged).
 * Duplicates change nothing. The configured participant set is only the
 * fallback quorum — a saga that recorded its own at start is judged against that one.
 */
public class RecordConfirmation {

    private final SagaStore sagas;
    private final Set<String> participants;

    public RecordConfirmation(SagaStore sagas, Set<String> participants) {
        this.sagas = sagas;
        this.participants = participants;
    }

    public Optional<Recorded> execute(UUID userId, UUID sagaId, String participant,
                                                Instant at) {
        return sagas.confirm(userId, sagaId, participant, participants, at);
    }

    /** The case, when its account's fate is already known; {@code sagaId} may be null. */
    public Optional<Decided> alreadyDecided(UUID sagaId) {
        return sagaId == null ? Optional.empty() : sagas.decided(sagaId);
    }
}
