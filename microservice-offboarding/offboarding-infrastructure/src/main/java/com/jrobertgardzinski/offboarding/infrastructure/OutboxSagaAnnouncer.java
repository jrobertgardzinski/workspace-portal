package com.jrobertgardzinski.offboarding.infrastructure;

import com.jrobertgardzinski.offboarding.application.SagaMessage;
import com.jrobertgardzinski.offboarding.application.SagaMessages;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.outbox.OutboxEvent;
import com.jrobertgardzinski.outbox.OutboxException;
import com.jrobertgardzinski.outbox.OutboxPublisher;
import com.jrobertgardzinski.outbox.TransactionalOutbox;
import org.slf4j.MDC;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

/**
 * The saga's voice, on the kernel's transactional outbox: every sentence of {@link SagaAnnouncer}
 * is spelt by {@link SagaMessages} and appended as a row on the connection of the scenario's own
 * transaction, then handed to the producer once — and only if — that transaction commits.
 *
 * <p>What this class decides is HOW a sentence travels: which topic carries it ({@link SagaTopics}),
 * which correlation id rides with it, which connection the row goes in on. Nothing here decides
 * WHAT the saga says or when: the scenarios do that, and they do it inside the transaction this
 * class writes into. Until 2026-11-28 the promise lived here instead, in the Kafka loop — send after
 * the commit, mark the saga announced once the broker had the outcome, charge a retry once its
 * re-command landed, re-send what never got the mark — and the estate's simulation, which runs
 * everything BELOW this layer, had to copy it by hand to be faithful.
 *
 * <p>The connection is the one {@code JdbcTransactions#dataSource()} hands out: inside a
 * transaction, that transaction's own (closing it leaves the transaction open), outside one a
 * pool connection that commits the row alone — which is correct too, there is nothing to be atomic
 * with.
 */
final class OutboxSagaAnnouncer implements SagaAnnouncer {

    /**
     * The widest correlation id the table stores ({@code cid varchar(64)}, the library's shape).
     * Security's own filter never lets a longer one in, but a record on a participant's topic may
     * carry anything, and a value the row cannot hold would fail the INSERT — and with it the
     * scenario's whole transaction, on every redelivery of the record.
     */
    static final int MAX_CID = 64;

    private final SagaMessages messages;
    private final SagaTopics topics;
    private final TransactionalOutbox outbox;
    private final DataSource transactional;
    private final AfterCommit afterCommit;
    private final OutboxPublisher publisher;

    OutboxSagaAnnouncer(SagaMessages messages, SagaTopics topics, TransactionalOutbox outbox,
                        DataSource transactional, AfterCommit afterCommit, OutboxPublisher publisher) {
        this.messages = messages;
        this.topics = topics;
        this.outbox = outbox;
        this.transactional = transactional;
        this.afterCommit = afterCommit;
        this.publisher = publisher;
    }

    @Override
    public void commandMark(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        append(messages.mark(sagaId, userId, policy, initiatedBy));
    }

    @Override
    public void commandErase(UUID sagaId, UUID userId, String policy, String initiatedBy) {
        append(messages.erase(sagaId, userId, policy, initiatedBy));
    }

    @Override
    public void commandRestore(UUID sagaId, UUID userId) {
        append(messages.restore(sagaId, userId));
    }

    @Override
    public void announcePurged(UUID sagaId, UUID userId, String email, UUID securitySagaId) {
        append(messages.purged(sagaId, userId, email, securitySagaId));
    }

    @Override
    public void announcePurgeFailed(UUID sagaId, UUID userId, String email, UUID securitySagaId,
                                    Set<String> confirmed) {
        append(messages.purgeFailed(sagaId, userId, email, securitySagaId, confirmed));
    }

    /**
     * A mark is waiting while its row is unpublished: written by a transaction that committed (or
     * by the one this question is asked in), and not yet confirmed by the broker. Asked on the
     * scenario's own connection, so a mark this very tick wrote counts too. Matched by type and key
     * ({@link SagaMessages#keyOf}: the leaver, or the case for a saga with no leaver id), the two
     * columns a row is sent under — which can also hold a case back for an older case's mark to
     * the same leaver still waiting, and that is the cautious side of the same question.
     */
    @Override
    public boolean markStillWaiting(UUID sagaId, UUID userId) {
        String waiting = "SELECT 1 FROM " + outbox.table().name()
                + " WHERE published_at IS NULL AND event_type = ? AND event_key = ?";
        try (Connection connection = transactional.getConnection();
             PreparedStatement select = connection.prepareStatement(waiting)) {
            select.setString(1, SagaMessages.MARK_COMMAND);
            select.setString(2, SagaMessages.keyOf(sagaId, userId));
            try (ResultSet rows = select.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException unreadable) {
            throw new OutboxException("could not ask the outbox whether the mark of saga " + sagaId
                    + " is still waiting — the sweep must not judge the case", unreadable);
        }
    }

    private void append(SagaMessage message) {
        OutboxEvent event = new OutboxEvent(message.id(), topics.topicFor(message.destination()),
                message.type(), message.key(), cidFor(message.sagaId(), MDC.get(KafkaLoop.CID_MDC)),
                message.payload());
        try (Connection connection = transactional.getConnection()) {
            outbox.append(connection, event);
        } catch (SQLException noConnection) {
            throw new OutboxException("could not reach the outbox for " + event.type() + " event "
                    + event.id() + " — the announcing transaction must not commit", noConnection);
        }
        // the first attempt, best effort and never waiting for the broker: what it misses, the
        // republisher sends. Parked until the commit, because a row the transaction may still take
        // back is not a word anybody may hear yet
        afterCommit.whenCommitted(() -> publisher.publishWithoutWaiting(event));
    }

    /**
     * The correlation id a sentence leaves with: the one of the record being handled, when there
     * is one (the consumer loop puts it in the MDC, so a command continues the trace of the
     * request that started the deletion), and otherwise one MINTED from the saga the sentence
     * belongs to.
     *
     * <p>Minted because the sweeper has no record to inherit from, and everything it sent used to go
     * out bare — so the trace died precisely on the failure paths (re-commands,
     * {@code PORTAL_PURGE_FAILED}), which is where an operator needs it most. Every sentence names
     * its saga, so the compensation's {@code RESTORE_USER_CONTENT} carries the same id as the
     * verdict it rides with: an operator following the verdict's id finds the command that was
     * supposed to give the content back. (Reading the id off the outcome and the retry only, as
     * the loop first did, left exactly that command bare.)
     *
     * <p>Deterministic on purpose: everything said about one case carries one id, so its messages
     * stay recognisable as one conversation in the logs. And free of personal data, because a saga
     * id names a CASE, not a person — the key already carries the address, the header must not add
     * a second copy of it.
     *
     * <p>What it does NOT do: reconnect to the cid of the HTTP request that began the deletion when
     * no record carries it any more. That would mean carrying the request's cid on the saga row (a
     * column, a migration, and the store's business) — worth doing, not worth smuggling in here.
     */
    static String cidFor(UUID sagaId, String inherited) {
        if (inherited != null && !inherited.isBlank() && inherited.length() <= MAX_CID) {
            return inherited;
        }
        return "saga-" + sagaId.toString().substring(0, 8);
    }
}
