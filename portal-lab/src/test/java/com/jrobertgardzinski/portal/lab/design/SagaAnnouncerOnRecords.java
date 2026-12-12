package com.jrobertgardzinski.portal.lab.design;

import com.jrobertgardzinski.closure.ClosureInitiator;
import com.jrobertgardzinski.closure.ClosureMessages;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.portal.lab.world.Message;
import com.jrobertgardzinski.portal.lab.world.Wire;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/**
 * What offboarding says, as {@code SagaMessages} spells it in offboarding-application, but as
 * records: one command to every participant on content-commands, one verdict to identity on
 * offboarding-events, both keyed by the leaver (by the case when there is no leaver). A verdict's id
 * is derived from the case and its type, so a repetition is the same message; the basis travels on
 * every command, SELF when the case has none.
 *
 * <p>{@link #markStillWaiting} asks what {@code OutboxSagaAnnouncer} asks its outbox table: is a
 * MARK under the leaver's key written and not yet sent. On the lab's wire that is a post the relay
 * holds ({@link Wire#stillUnsent}). A design can be built that answers no, as
 * {@code RenderingAnnouncer} does: the control that shows the question matters.
 */
public final class SagaAnnouncerOnRecords implements SagaAnnouncer {

    private final Consumer<Wire.Post> outbox;
    private final BiPredicate<UUID, UUID> markUnsent;

    public SagaAnnouncerOnRecords(Consumer<Wire.Post> outbox, BiPredicate<UUID, UUID> markUnsent) {
        this.outbox = outbox;
        this.markUnsent = markUnsent;
    }

    /** The question asked of the wire: a MARK under this key, written and not yet sent. */
    public static BiPredicate<UUID, UUID> markUnsentOn(Wire wire) {
        return (sagaId, userId) -> wire.stillUnsent(post -> Wire.CONTENT_COMMANDS.equals(post.topic())
                && keyOf(sagaId, userId).equals(post.key())
                && post.message() instanceof Message.Command command
                && ClosureMessages.PURGE_USER_CONTENT.equals(command.type()));
    }

    @Override
    public void commandMark(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        command(ClosureMessages.PURGE_USER_CONTENT, sagaId, userId, policy, initiatedBy);
    }

    @Override
    public void commandErase(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        command(ClosureMessages.ERASE_USER_CONTENT, sagaId, userId, policy, initiatedBy);
    }

    @Override
    public void commandRestore(UUID sagaId, UUID userId) {
        command(ClosureMessages.RESTORE_USER_CONTENT, sagaId, userId, null, null);
    }

    @Override
    public void announcePurged(UUID sagaId, UUID userId, String email, UUID securitySagaId) {
        verdict(ClosureMessages.PORTAL_CONTENT_PURGED, sagaId, userId, email, securitySagaId, null);
    }

    @Override
    public void announcePurgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                                    Set<String> confirmed) {
        verdict(ClosureMessages.PORTAL_PURGE_FAILED, sagaId, userId, email, securitySagaId,
                List.copyOf(new TreeSet<>(confirmed)));
    }

    @Override
    public boolean markStillWaiting(UUID sagaId, UUID userId) {
        return markUnsent.test(sagaId, userId);
    }

    private void command(String type, UUID sagaId, UUID userId, String policy, String initiatedBy) {
        outbox.accept(new Wire.Post(Wire.CONTENT_COMMANDS, keyOf(sagaId, userId), new Message.Command(
                type, sagaId.toString(), userId == null ? null : userId.toString(),
                initiatedBy == null ? ClosureInitiator.SELF.wire() : initiatedBy, policy)));
    }

    private void verdict(String type, UUID sagaId, UUID userId, String email, UUID securitySagaId,
                         List<String> confirmed) {
        String id = UUID.nameUUIDFromBytes((sagaId + "|" + type).getBytes(StandardCharsets.UTF_8)).toString();
        outbox.accept(new Wire.Post(Wire.OFFBOARDING_EVENTS, keyOf(sagaId, userId), new Message.Verdict(
                id, type, email, securitySagaId == null ? null : securitySagaId.toString(), confirmed)));
    }

    private static String keyOf(UUID sagaId, UUID userId) {
        return userId == null ? sagaId.toString() : userId.toString();
    }
}
