package com.jrobertgardzinski.portal.lab.design;

import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.email.domain.InvalidEmailException;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.security.orchestration.account.CompensatePurge;
import com.jrobertgardzinski.security.orchestration.account.CompletePurge;

import java.util.Optional;
import java.util.UUID;

/**
 * What security's {@code OffboardingOutcomeListener} does with offboarding's verdict, below the
 * line the lab may not cross: PURGED runs {@link CompletePurge}, FAILED runs {@link CompensatePurge},
 * each once per message id through {@link OrchestrationRunner#runOnce} on a runner with an inbox —
 * and a verdict with no id is acted on every time it arrives, as the listener does for
 * hand-published outcomes.
 *
 * <p>The saga it settles is the one the verdict names; a verdict that names none, or one that is
 * not an id, settles whichever deletion is running for the address (the listener's
 * {@code sagaOf}). The address is read inside the scenario, so an unreadable one is the scenario's
 * answer, not a failure.
 */
public final class IdentityGlue {

    private final CompletePurge complete;
    private final CompensatePurge compensate;
    private final OrchestrationRunner runnerWithInbox;

    public IdentityGlue(CompletePurge complete, CompensatePurge compensate, OrchestrationRunner runnerWithInbox) {
        this.complete = complete;
        this.compensate = compensate;
        this.runnerWithInbox = runnerWithInbox;
    }

    /**
     * What the scenario answered — a {@code Delivery} when the verdict carried an id, the bare
     * result when it did not — or nothing, for anything that is not a verdict.
     */
    public Optional<Object> handle(Message message) {
        if (!(message instanceof Message.Verdict verdict)) {
            return Optional.empty();
        }
        boolean purged = ClosureMessages.PORTAL_CONTENT_PURGED.equals(verdict.type());
        if (!purged && !ClosureMessages.PORTAL_PURGE_FAILED.equals(verdict.type())) {
            return Optional.empty();
        }
        Optional<UUID> sagaId = sagaOf(verdict.sagaId());
        Optional<String> email = Optional.ofNullable(verdict.email());
        String id = verdict.id();
        if (id == null || id.isBlank()) {
            return Optional.of(purged
                    ? runnerWithInbox.run(complete, new CompletePurge.Input(sagaId, () -> read(email)))
                    : runnerWithInbox.run(compensate, new CompensatePurge.Input(sagaId, () -> read(email))));
        }
        return Optional.of(purged
                ? runnerWithInbox.runOnce(id, complete, new CompletePurge.Input(sagaId, () -> read(email)))
                : runnerWithInbox.runOnce(id, compensate, new CompensatePurge.Input(sagaId, () -> read(email))));
    }

    private static Email read(Optional<String> email) {
        return email.map(Email::of).orElseThrow(InvalidEmailException::missing);
    }

    private static Optional<UUID> sagaOf(String raw) {
        try {
            return Optional.ofNullable(raw).map(UUID::fromString);
        } catch (IllegalArgumentException notASagaId) {
            return Optional.empty();
        }
    }
}
