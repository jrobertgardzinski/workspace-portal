package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.offboarding.domain.AccountFate;
import com.jrobertgardzinski.offboarding.domain.Decided;
import com.jrobertgardzinski.offboarding.usecase.DecideByAccountFate;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Identity says what became of the account, and the hidden content follows it: destroyed when the
 * account is gone, given back when it stays. Nothing is destroyed before this word, so an account
 * that could not be deleted never loses its content.
 */
public final class SettleContent extends AllOrNothing<SettleContent.Input, SettleContent.Result> {

    private final DecideByAccountFate decide;
    private final SagaAnnouncer announcer;
    private final Clock clock;

    public SettleContent(DecideByAccountFate decide, SagaAnnouncer announcer, Clock clock) {
        this.decide = decide;
        this.announcer = announcer;
        this.clock = clock;
    }

    /** The candidate throws {@link IllegalArgumentException} with what it could not read. */
    public record Input(Supplier<UUID> sagaIdCandidate, AccountFate fate) {
    }

    public sealed interface Result {

        /** The case is decided and the participants commanded. */
        record Settled(Decided decided) implements Result {
        }

        /** No case was waiting for this word: a repeat, or a case this service does not know. */
        record NothingToSettle(UUID sagaId) implements Result {
        }

        /** The word names no case that could be read. */
        record Unplaceable(String refusal) implements Result {
        }
    }

    @Override
    protected Result execute(Input input) {
        UUID sagaId;
        try {
            sagaId = input.sagaIdCandidate().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.Unplaceable(unreadable.getMessage());
        }
        Optional<Decided> decided = decide.execute(sagaId, input.fate(), Instant.now(clock));
        if (decided.isEmpty()) {
            return new Result.NothingToSettle(sagaId);
        }
        announcer.commandWhatFollows(decided.get());
        return new Result.Settled(decided.get());
    }
}
