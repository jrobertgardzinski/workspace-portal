package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.domain.Recorded;
import com.jrobertgardzinski.offboarding.usecase.RecordConfirmation;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * A participant says it has marked a person's content: write it down, and when it was the last
 * one the case waited for, the case is complete.
 */
public final class RecordPurgeConfirmation
        extends AllOrNothing<RecordPurgeConfirmation.Input, RecordPurgeConfirmation.Result> {

    private final RecordConfirmation confirm;
    private final Clock clock;

    public RecordPurgeConfirmation(RecordConfirmation confirm, Clock clock) {
        this.confirm = confirm;
        this.clock = clock;
    }

    /** Each candidate throws {@link IllegalArgumentException} with what it could not read. */
    public record Input(
            Supplier<UUID> userIdCandidate,
            Supplier<Optional<UUID>> sagaIdCandidate,
            Supplier<String> participantCandidate) {
    }

    public sealed interface Result {

        /** Every participant has marked: the case is complete, and the erasure may be commanded. */
        record Completed(UUID userId, Recorded recorded) implements Result {
        }

        /** Written down; other participants are still to answer. */
        record StillWaiting(UUID userId) implements Result {
        }

        /** No case is waiting for this confirmation. */
        record Stray(UUID userId) implements Result {
        }

        /** The confirmation cannot be placed: one reason per thing that could not be read. */
        record Unplaceable(List<String> refusals) implements Result {
        }
    }

    @Override
    protected Result execute(Input input) {
        List<String> refusals = new ArrayList<>();
        UUID userId = read(input.userIdCandidate(), refusals);
        Optional<UUID> sagaId = read(input.sagaIdCandidate(), refusals);
        if (!refusals.isEmpty()) {
            return new Result.Unplaceable(List.copyOf(refusals));
        }
        Optional<Recorded> landed = confirm.execute(userId, sagaId.orElse(null),
                input.participantCandidate().get(), Instant.now(clock));
        if (landed.isEmpty()) {
            return new Result.Stray(userId);
        }
        return landed.get().completedSaga()
                ? new Result.Completed(userId, landed.get())
                : new Result.StillWaiting(userId);
    }

    private static <T> T read(Supplier<T> candidate, List<String> refusals) {
        try {
            return candidate.get();
        } catch (IllegalArgumentException unreadable) {
            refusals.add(unreadable.getMessage());
            return null;
        }
    }
}
