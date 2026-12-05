package com.jrobertgardzinski.offboarding.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jrobertgardzinski.offboarding.application.SagaMessages;
import com.jrobertgardzinski.offboarding.usecase.SagaAnnouncer;
import com.jrobertgardzinski.orchestration.jdbc.JdbcTransactions;
import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.jrobertgardzinski.outbox.OutboxPublisher;
import com.jrobertgardzinski.outbox.OutboxRepublisher;
import com.jrobertgardzinski.outbox.OutboxTable;
import com.jrobertgardzinski.outbox.RepublisherSettings;
import com.jrobertgardzinski.outbox.TransactionalOutbox;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;

/**
 * The saga's outbox, assembled: the table V2 creates, the port the scenarios speak through, the
 * transaction engine that knows when a commit happened, and the relay — a first attempt after
 * every commit, and the kernel's republisher behind it, which is the actual guarantee. One class
 * so that Main and the transport tests build the same thing and cannot drift apart.
 *
 * <p>The relay's dials are the library's {@link RepublisherSettings#defaults}, the ones memes and
 * comments run: a row unconfirmed for 60s (two of the producer's 30s delivery timeouts — the
 * first attempt has certainly given up by then) is re-sent, oldest first, and a delivered row is
 * kept {@link #RETENTION} for the question "did we really send that, and when?". Constants and not
 * environment, for the reason Main gives for the saga's own clocks: nothing in the estate would set
 * them, and a dial nobody turns is machinery guarding a door nobody opens.
 */
final class SagaOutbox {

    /** The table V2 creates, from the library's own {@link OutboxTable#ddl()}. */
    static final OutboxTable TABLE = OutboxTable.named("offboarding_outbox");

    /**
     * How long a DELIVERED row is kept. A day, as in memes and comments — and not the saga's thirty:
     * a verdict's row carries the leaver's address, and once it is delivered the row's only use is
     * forensic.
     */
    static final Duration RETENTION = Duration.ofHours(24);

    private final AfterCommit transactions;
    private final KafkaDispatch dispatch = new KafkaDispatch();
    private final OutboxRepublisher republisher;
    private final SagaAnnouncer announcer;

    SagaOutbox(DataSource pool, JdbcTransactions engine, SagaTopics topics, ObjectMapper mapper,
               Clock clock) {
        this(pool, engine, topics, mapper, clock, RepublisherSettings.defaults(RETENTION));
    }

    /**
     * Test seam: the transport tests shrink the republisher's minimum age so that proving "an
     * unsent row is sent after all" takes seconds rather than the production minute.
     *
     * @param pool   the plain pool, for the relay's own short statements — marking a row published,
     *               polling, reaping — which must NOT join anybody's transaction
     * @param engine the engine whose transactions the rows are written in
     */
    SagaOutbox(DataSource pool, JdbcTransactions engine, SagaTopics topics, ObjectMapper mapper,
               Clock clock, RepublisherSettings settings) {
        this.transactions = new AfterCommit(engine);
        TransactionalOutbox outbox = new TransactionalOutbox(TABLE, pool::getConnection, clock);
        OutboxPublisher publisher = new OutboxPublisher(outbox, dispatch);
        this.republisher = new OutboxRepublisher(outbox, publisher, settings);
        this.announcer = new OutboxSagaAnnouncer(new SagaMessages(mapper), topics, outbox,
                engine.dataSource(), transactions, publisher);
    }

    /** The engine to give the runner: the JDBC one, plus the first attempt after each commit. */
    Transactions transactions() {
        return transactions;
    }

    /** The port the scenarios speak through. */
    SagaAnnouncer announcer() {
        return announcer;
    }

    /** The send, waiting for the producer the loop will start. */
    KafkaDispatch dispatch() {
        return dispatch;
    }

    /** One pass of the guarantee: whoever schedules it decides how often. */
    OutboxRepublisher republisher() {
        return republisher;
    }
}
