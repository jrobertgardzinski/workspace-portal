package com.jrobertgardzinski.portal.lab.design;

import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.offboarding.orchestration.OpenOffboarding;
import com.jrobertgardzinski.offboarding.orchestration.RecordPurgeConfirmation;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.portal.lab.world.Message;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

/**
 * Offboarding's glue, which production keeps above the line the lab may not cross: which arrival
 * goes to which scenario, and how a record becomes its input. It is {@code EventsRouter} (in
 * offboarding-application) read off as records, field by field, with the same refusals, so that a
 * test can hand both the same arrivals and compare what they made of them.
 *
 * <p>Two arrivals mean something. A deletion fact from security opens the case
 * ({@link OpenOffboarding}); a confirmation from a participant records it
 * ({@link RecordPurgeConfirmation}), under the name the topic gives the sender — never a name the
 * message gives itself. Everything else on those topics is somebody else's conversation, and is
 * left alone.
 */
public final class OffboardingGlue {

    /** The sender the security-events topic stands for. */
    public static final String SECURITY = "security";

    /** The router's cap on an administrator's conditions; over it, the case opens without them. */
    public static final int MAX_POLICY_BYTES = 8 * 1024;

    private final OpenOffboarding open;
    private final RecordPurgeConfirmation record;
    private final OrchestrationRunner runner;

    public OffboardingGlue(OpenOffboarding open, RecordPurgeConfirmation record, OrchestrationRunner runner) {
        this.open = open;
        this.record = record;
        this.runner = runner;
    }

    /**
     * One arrival.
     *
     * @param source  who the topic says sent it: {@link #SECURITY} or a participant's name
     * @return what the scenario answered, or empty when the arrival was not this glue's
     */
    public Optional<Object> handle(String source, Message message) {
        if (SECURITY.equals(source) && message instanceof Message.AccountDeletionRequested fact) {
            return Optional.of(runner.run(open, opening(fact)));
        }
        if (!SECURITY.equals(source) && message instanceof Message.Confirmation confirmation) {
            return Optional.of(runner.run(record, recording(confirmation, source)));
        }
        return Optional.empty();
    }

    /** The fact as {@code EventsRouter#onDeletionRequested} reads it. */
    public static OpenOffboarding.Input opening(Message.AccountDeletionRequested fact) {
        return new OpenOffboarding.Input(
                () -> requiredUuid(fact.id(), "ID"),
                () -> requiredText(fact.email(), "EMAIL"),
                () -> optionalUuid(fact.sagaId(), "SAGAID"),
                () -> policyOf(fact.policy()),
                () -> requiredUuid(fact.userId(), "USERID"),
                () -> ClosureInitiator.of(textOf(fact.initiatedBy())).wire());
    }

    /** The confirmation as {@code EventsRouter#onConfirmation} reads it. */
    public static RecordPurgeConfirmation.Input recording(Message.Confirmation confirmation, String participant) {
        return new RecordPurgeConfirmation.Input(
                () -> requiredUuid(confirmation.userId(), "USERID"),
                () -> optionalUuid(confirmation.sagaId(), "SAGAID"),
                () -> participant);
    }

    private static UUID requiredUuid(String raw, String field) {
        if (raw == null) {
            throw new IllegalArgumentException(field + "_MISSING");
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException mangled) {
            throw new IllegalArgumentException(field + "_MANGLED");
        }
    }

    private static String requiredText(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(field + "_BLANK");
        }
        return raw;
    }

    private static Optional<UUID> optionalUuid(String raw, String field) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException mangled) {
            throw new IllegalArgumentException(field + "_MANGLED");
        }
    }

    /** Conditions over the cap are dropped, not refused: the case opens on the participants' defaults. */
    private static Optional<String> policyOf(String raw) {
        if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > MAX_POLICY_BYTES) {
            return Optional.empty();
        }
        return Optional.of(raw);
    }

    /** A field the record does not have reads as empty text, as a missing JSON field does. */
    private static String textOf(String raw) {
        return raw == null ? "" : raw;
    }
}
