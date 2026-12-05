package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.usecase.BeginOffboarding;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Identity says a person's account is going: open the case for their content, or join the one
 * already open for the same fact.
 *
 * <p>The fact is read whole before anything is decided: the three things without which the case
 * cannot be placed (the address, the fact's id, identity's saga id when there is one) together,
 * so a refusal names every one of them; then the person's choices about their content; then the
 * user id the participants know them by.
 *
 * <p>What the case says when it opens — the mark to the participants, or the verdict when there is
 * nobody to command — is said here, inside the transaction that opened it, so the words and the
 * saga row commit together or not at all.
 */
public final class OpenOffboarding extends AllOrNothing<OpenOffboarding.Input, OpenOffboarding.Result> {

    private final BeginOffboarding begin;
    private final SagaAnnouncer announcer;
    private final Clock clock;

    public OpenOffboarding(BeginOffboarding begin, SagaAnnouncer announcer, Clock clock) {
        this.begin = begin;
        this.announcer = announcer;
        this.clock = clock;
    }

    /**
     * Each candidate throws {@link IllegalArgumentException} with what it could not read.
     * {@code policyCandidate} is the person's choices as stored JSON, empty when there are none or
     * they could not be taken.
     */
    public record Input(
            Supplier<UUID> factIdCandidate,
            Supplier<String> emailCandidate,
            Supplier<Optional<UUID>> securitySagaIdCandidate,
            Supplier<Optional<String>> policyCandidate,
            Supplier<UUID> userIdCandidate,
            Supplier<String> initiatedByCandidate) {
    }

    public sealed interface Result {

        /** The participants have been commanded to mark the person's content. */
        record PurgeCommanded(UUID sagaId, UUID userId, String email, Optional<String> policy, String initiatedBy)
                implements Result {
        }

        /** No participant is configured: nothing to purge, this call closed the case and said so. */
        record PurgedAtOnce(UUID sagaId, String email, Optional<UUID> securitySagaId) implements Result {
        }

        /** Nothing to purge here, and the case is not this call's to close. */
        record NothingToAnnounce(UUID sagaId, String email) implements Result {
        }

        /** The case cannot be placed: one reason per thing that could not be read. */
        record Unplaceable(List<String> refusals) implements Result {
        }

        /** The participants know a person by their user id, and the fact gives none. */
        record NoUserId(String refusal) implements Result {
        }
    }

    @Override
    protected Result execute(Input input) {
        List<String> refusals = new ArrayList<>();
        String email = read(input.emailCandidate(), refusals);
        UUID factId = read(input.factIdCandidate(), refusals);
        Optional<UUID> securitySagaId = read(input.securitySagaIdCandidate(), refusals);
        if (!refusals.isEmpty()) {
            return new Result.Unplaceable(List.copyOf(refusals));
        }
        Optional<String> policy = input.policyCandidate().get();
        UUID userId;
        try {
            userId = input.userIdCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.NoUserId(unreadable.getMessage());
        }
        String initiatedBy = input.initiatedByCandidate().get();

        BeginOffboarding.Begun begun = begin.execute(factId, email, policy.orElse(null),
                securitySagaId.orElse(null), initiatedBy, userId, Instant.now(clock));
        if (!begun.nothingToPurge()) {
            // a replayed fact commands again, as it always did: the participants are idempotent,
            // and a mark that never arrived the first time is exactly what a replay is for
            announcer.commandMark(begun.sagaId(), userId, policy.orElse(null), initiatedBy);
            return new Result.PurgeCommanded(begun.sagaId(), userId, email, policy, initiatedBy);
        }
        if (begun.completedNow()) {
            announcer.announcePurged(begun.sagaId(), userId, email, securitySagaId.orElse(null));
            return new Result.PurgedAtOnce(begun.sagaId(), email, securitySagaId);
        }
        return new Result.NothingToAnnounce(begun.sagaId(), email);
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
